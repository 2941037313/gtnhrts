package com.rtsforeman.legacy.ui.island;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.ai.AiAgentController;
import com.rtsforeman.legacy.api.ui.AiUiApi;
import com.rtsforeman.legacy.api.ui.BeesUiApi;
import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.api.ui.CropsUiApi;
import com.rtsforeman.legacy.api.ui.DemolitionUiApi;
import com.rtsforeman.legacy.api.ui.OreSimUiApi;
import com.rtsforeman.legacy.api.ui.ProjectionUiApi;
import com.rtsforeman.legacy.api.ui.RtsUiApi;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.RtsKeyHandler;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.TaskReport;
import com.rtsforeman.legacy.ui.glass.UiScaleFrame;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * GTNH-RTS 与 MuoniumPlayer v2.7.1-gtnh.3 之间的无缝双模桥接层。
 *
 * <ul>
 *   <li><b>未安装 MuoniumPlayer 时</b>：{@link #isMuoniumIslandActive()} 返回 {@code false}；
 *       由 {@link RtsDynamicIsland} 渲染外观一致的独立灵动岛，轮播 2 个页面
 *       （{@code FPS/Ping/时钟 <-> GTNH-RTS 队列/建造/AI}）。</li>
 *   <li><b>已安装 MuoniumPlayer 时</b>：{@code MixinMuoniumIslandAmbientStatus} 在不修改 MuoniumPlayer JAR 的前提下
 *       挂钩 {@code IslandAmbientStatus.capture(long)}，并自动隐藏 GTNH-RTS 的独立灵动岛，
 *       仅由 MuoniumPlayer 自身的单个 Skija 灵动岛无缝轮播 3 个页面：
 *       {@code FPS/Ping/时钟 -> 正在播放音乐 -> GTNH-RTS 队列/建造/AI}。</li>
 * </ul>
 */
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
    private static volatile boolean mixinObserved;
    private static volatile RotationPage lockedPage; // null 表示自动轮播
    private static volatile String lastPublishedTone = "info";
    private static volatile long lastPublishedAtMs = 0L;

    // 指向 MuoniumPlayer 的缓存反射句柄（仅在加载了 MuoniumPlayer 时初始化）
    private static volatile boolean reflectionInit;
    private static Method mDescribeNowPlaying;
    private static Method mCaptureStatus;
    private static Method mCaptureNowPlaying;
    private static Method mSnapshotIsEmpty;
    private static Method mSampleMoving;
    private static Field fCurrentlyPlaying;
    private static Method mMusicGetName;
    private static Method mMusicGetArtists;
    private static Field fHudIslandStyle;
    private static Method mHudSave;
    private static Method mPublishNotice3;
    private static Object noticeTypeTheme;
    private static Object noticeTypeSuccess;
    private static Object noticeTypeError;
    private static Method mIslandBeginTransition;
    private static Method mIslandPrepareAbsorb;
    private static Method mIslandAbsorbImpact;
    private static Method mIslandCancelTransition;
    private static Method mIslandLiveBounds;
    private static Method mIslandAnchorBounds;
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

    /** 当屏幕上的唯一共享灵动岛归 MuoniumPlayer 接管时返回 true。 */
    public static boolean isMuoniumIslandActive() {
        return isMuoniumLoaded() && mixinObserved;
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

    /**
     * 由可选的后置 Mixin {@code MixinMuoniumIslandAmbientStatus} 在
     * {@code com.muoniumplayer.core.rendering.IslandAmbientStatus.capture(long)} 头部（HEAD）调用。
     */
    public static void onMuoniumAmbientCapture(long now, CallbackInfoReturnable<Object> cir) {
        mixinObserved = true;
        if (!RtsConfig.showHud) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;

        ensureMuoniumHandles();
        if (mDescribeNowPlaying == null) return;

        RtsSummarySnapshot liveSummary = captureLiveRtsSummary();
        boolean hasMusic = hasCurrentMusicTrack();
        RotationPage page = liveSummary.report != null && liveSummary.report.alert()
                ? RotationPage.RTS_QUEUE : currentActivePage(now, hasMusic, liveSummary.taskActive || isTaskRunningOrPaused());
        try {
            boolean moving = false;
            if (mSampleMoving != null) {
                Object mv = mSampleMoving.invoke(null, now);
                moving = Boolean.TRUE.equals(mv);
            }
            if (page == RotationPage.STATUS) {
                if (mCaptureStatus != null) {
                    Object snap = mCaptureStatus.invoke(null, now, moving);
                    if (snap != null && !isSnapshotEmpty(snap)) {
                        cir.setReturnValue(snap);
                    }
                }
                return;
            }
            if (page == RotationPage.NOW_PLAYING) {
                if (mCaptureNowPlaying != null) {
                    Object snap = mCaptureNowPlaying.invoke(null, now, moving);
                    if (snap != null && !isSnapshotEmpty(snap)) {
                        cir.setReturnValue(snap);
                        return;
                    }
                }
                // 若曲目在帧中途消失，则回退至常规状态页
                if (mCaptureStatus != null) {
                    Object snap = mCaptureStatus.invoke(null, now, moving);
                    if (snap != null && !isSnapshotEmpty(snap)) {
                        cir.setReturnValue(snap);
                    }
                }
                return;
            }

            // RotationPage.RTS_QUEUE：将实时 GTNH-RTS 队列 / 建造 / AI 遥测信息注入 MuoniumPlayer 的灵动岛
            if (liveSummary.title == null || liveSummary.title.isEmpty()) {
                return;
            }
            Object snapshot = mDescribeNowPlaying.invoke(null, liveSummary.title, liveSummary.sub, now, moving);
            if (snapshot != null && !isSnapshotEmpty(snapshot)) {
                cir.setReturnValue(snapshot);
            }
        } catch (Throwable ignored) {
            // 若内部方法签名变动则静默降级，绝不干扰 MuoniumPlayer 正常运行
        }
    }

    private static boolean isSnapshotEmpty(Object snapshot) {
        if (snapshot == null) return true;
        if (mSnapshotIsEmpty == null) return false;
        try {
            return Boolean.TRUE.equals(mSnapshotIsEmpty.invoke(snapshot));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 发布高优先级灵动岛通知（若已联动则发往 MuoniumPlayer，否则发往独立灵动岛）。 */
    public static void publishNotice(String title, String value, String tone) {
        String safeTone = (tone != null && !tone.isEmpty()) ? tone : "info";
        lastPublishedTone = safeTone;
        lastPublishedAtMs = System.currentTimeMillis();
        try {
            RtsDynamicIsland.get().publishNotice(title, value, safeTone, 2400L);
        } catch (Throwable ignored) {
            // 兼容无头测试与专用服务端环境（类路径无 LWJGL/GuiScreen 时安全跳过）
        }
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        if (mPublishNotice3 != null && noticeTypeTheme != null) {
            try {
                Object chosenType = noticeTypeTheme;
                if ("ok".equals(safeTone) && noticeTypeSuccess != null) {
                    chosenType = noticeTypeSuccess;
                } else if (("err".equals(safeTone) || "warn".equals(safeTone)) && noticeTypeError != null) {
                    chosenType = noticeTypeError;
                }
                mPublishNotice3.invoke(null, chosenType,
                        title != null ? title : "GTNH-RTS",
                        value != null ? value : "");
            } catch (Throwable ignored) {
            }
        }
    }

    /** 根据持久化 ID（0/2/6/7/8）获取 MuoniumPlayer v2.7.1-gtnh.3 官方灵动岛样式显示名称。 */
    public static String styleName(int styleId) {
        switch (styleId) {
            case 0: return RtsI18n.zhEn("经典胶囊", "Classic Pill");
            case 2: return RtsI18n.zhEn("紧凑状态", "Compact Status");
            case 6: return RtsI18n.zhEn("液态玻璃", "Liquid Glass");
            case 7: return RtsI18n.zhEn("回弹胶囊", "Bounce Capsule");
            case 8: return RtsI18n.zhEn("音乐胶囊", "Music Capsule");
            default: return RtsI18n.zhEn("紧凑状态", "Compact Status");
        }
    }

    /** 将灵动岛样式 ID（0/2/6/7/8）同步写入 GTNH-RTS 配置及已加载的 MuoniumPlayer HudConfig。 */
    public static void syncIslandStyle(int styleId) {
        RtsConfig.uiIslandStyle = styleId;
        RtsConfig.save();
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        if (fHudIslandStyle != null) {
            try {
                fHudIslandStyle.setInt(null, styleId);
                if (mHudSave != null) mHudSave.invoke(null);
            } catch (Throwable ignored) {
            }
        }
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
        return readMuoniumBounds(mIslandLiveBounds);
    }

    /** 查询 MuoniumPlayer 紧凑态灵动岛边界并换算为 UiScaleFrame CSS 像素坐标；不可用时返回 null。 */
    public static double[] getCompactIslandBounds() {
        return readMuoniumBounds(mIslandAnchorBounds);
    }

    private static double[] readMuoniumBounds(Method getter) {
        if (!isMuoniumIslandActive() || getter == null) return null;
        ensureMuoniumHandles();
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

        public final String title;
        public final String sub;
        public final String idleTitle;
        public final String idleSub;
        public final int modeId;
        public final boolean taskActive;
        public final boolean taskPaused;
        public final TaskReport report;
        public final String stages;
        public final double progress;

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, double progress) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, false, progress);
        }

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, boolean taskPaused, double progress) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, taskPaused, progress, null, "");
        }

        private RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                   int modeId, boolean taskActive, boolean taskPaused, double progress,
                                   TaskReport report, String stages) {
            this.report = report;
            this.stages = stages;
            this.title = title != null ? title : "GTNH-RTS";
            this.sub = sub != null ? sub : "";
            this.idleTitle = idleTitle != null ? idleTitle : RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready");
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
        String readyTitle = RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready");
        try {
            String builderKey = RtsKeyHandler.builderKeyLabel();
            String openKey = RtsKeyHandler.openRtsKeyLabel();
            return new String[] {
                    readyTitle,
                    "[" + builderKey + "] 3D · [" + openKey + "] " + RtsI18n.zhEn("控制台", "Console")
            };
        } catch (Throwable ignored) {
            return new String[] { readyTitle, RtsI18n.zhEn("[G] 3D · [B] 控制台", "[G] 3D · [B] Console") };
        }
    }

    /** 单趟采集实时 RTS 状态、运行模式、进度与空闲基线文案。 */
    public static RtsSummarySnapshot captureLiveRtsSummary() {
        String[] idle = buildIdleRtsSummary();
        try {
            CraftingUiApi.ActiveJobSnapshot job = RtsUiApi.crafting().getActiveJob();
            TaskReport report = TaskManager.get().taskReport();
            if (report != null) {
                boolean crafting = job != null && job.active;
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
                return new RtsSummarySnapshot(RtsI18n.zhEn("[RTS AI] 执行中", "[RTS AI] Running"), trim(ai.activePhase, 22),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_AI, true, 0.0);
            }

            ProjectionUiApi.ProjectionStatusSnapshot ps = RtsUiApi.projection().getStatus();
            DemolitionUiApi.DemolitionStatusSnapshot ds = RtsUiApi.demolition().getStatus();
            if (ps.pendingOrActiveCount > 0 || ds.queueSize > 0) {
                String title = RtsI18n.zhEn(
                        "[RTS] 投影 " + ps.pendingOrActiveCount + " · 拆除 " + ds.queueSize,
                        "[RTS] Build " + ps.pendingOrActiveCount + " · Break " + ds.queueSize);
                String sub = (ps.autoBuildEnabled ? RtsI18n.zhEn("自建开", "Auto ON") : RtsI18n.zhEn("自建停", "Auto OFF"))
                        + (ps.useAe2DirectPickBlock ? RtsI18n.zhEn(" · AE2直拉", " · AE2 Direct") : "");
                return new RtsSummarySnapshot(title, sub, idle[0], idle[1],
                        RtsSummarySnapshot.MODE_PROJECTION, true, 0.0);
            }

            OreSimUiApi.OreSimStatusSnapshot ore = RtsUiApi.oresim().getStatus();
            if (ore.minerActive) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("[RTS 挖矿] 已挖 " + ore.minedCount, "[RTS Miner] Mined " + ore.minedCount),
                        trim(ore.minerStatus, 20),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_MINING, true, 0.0);
            }

            CropsUiApi.CropsStatusSnapshot crops = RtsUiApi.crops().getStatus();
            if (crops.active) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("[RTS 农业] 杂交运行中", "[RTS Crops] Breeding"),
                        trim(crops.stageLabel.isEmpty() ? crops.statusText : crops.stageLabel, 20),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_CROPS, true, 0.0);
            }

            BeesUiApi.BeesStatusSnapshot bees = RtsUiApi.bees().getStatus();
            if (bees.active) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("[RTS 养蜂] 第" + bees.generationsCompleted + "代", "[RTS Bees] Gen " + bees.generationsCompleted),
                        trim(bees.statusText, 20),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_BEES, true, 0.0);
            }

            int qCount = RtsUiApi.crafting().getQueueEntries().size();
            String lastNotice = TaskManager.get().getLastNotice();
            if (qCount > 0) {
                String openKey = RtsKeyHandler.openRtsKeyLabel();
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("[RTS 队列] 待产 " + qCount + " 项", "[RTS Queue] " + qCount + " pending"),
                        RtsI18n.zhEn("按 [" + openKey + "] 打开控制台启动", "Press [" + openKey + "] to start in Console"),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_QUEUE, false, 0.0);
            }
            if (lastNotice != null && !lastNotice.isEmpty()
                    && (System.currentTimeMillis() - TaskManager.get().getLastNoticeTimeMs()) < 10_000L) {
                return new RtsSummarySnapshot("[GTNH-RTS]", trim(lastNotice, 24),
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
                Class<?> ambientCls = Class.forName("com.muoniumplayer.core.rendering.IslandAmbientStatus");
                mDescribeNowPlaying = ambientCls.getDeclaredMethod("describeNowPlaying",
                        String.class, String.class, long.class, boolean.class);
                mDescribeNowPlaying.setAccessible(true);
                mCaptureStatus = ambientCls.getDeclaredMethod("captureStatus", long.class, boolean.class);
                mCaptureStatus.setAccessible(true);
                mCaptureNowPlaying = ambientCls.getDeclaredMethod("captureNowPlaying", long.class, boolean.class);
                mCaptureNowPlaying.setAccessible(true);
                mSampleMoving = ambientCls.getDeclaredMethod("sampleMoving", long.class);
                mSampleMoving.setAccessible(true);
                Class<?> snapCls = Class.forName("com.muoniumplayer.core.rendering.IslandAmbientStatus$Snapshot");
                mSnapshotIsEmpty = snapCls.getDeclaredMethod("isEmpty");
                mSnapshotIsEmpty.setAccessible(true);
            } catch (Throwable ignored) {
            }
            try {
                Class<?> cmCls = Class.forName("com.muoniumplayer.core.ncm.music.CloudMusic");
                fCurrentlyPlaying = cmCls.getField("currentlyPlaying");
                Class<?> musicCls = Class.forName("com.muoniumplayer.core.ncm.music.dto.Music");
                mMusicGetName = musicCls.getMethod("getName");
                mMusicGetArtists = musicCls.getMethod("getArtistsName");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> hudCfg = Class.forName("com.muoniumplayer.core.settings.HudConfig");
                fHudIslandStyle = hudCfg.getField("dynamicIslandStyle");
                mHudSave = hudCfg.getMethod("save");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> islandCls = Class.forName("com.muoniumplayer.core.rendering.DownloadDynamicIsland");
                Class<?> noticeTypeCls = Class.forName("com.muoniumplayer.core.rendering.DownloadDynamicIsland$IslandNoticeType");
                Object[] constants = noticeTypeCls.getEnumConstants();
                if (constants != null && constants.length > 0) {
                    noticeTypeTheme = constants[0];
                    for (Object c : constants) {
                        String cname = String.valueOf(c);
                        if ("THEME".equals(cname)) noticeTypeTheme = c;
                        else if ("REFRESH_SUCCESS".equals(cname)) noticeTypeSuccess = c;
                        else if ("REFRESH_ERROR".equals(cname)) noticeTypeError = c;
                    }
                    mPublishNotice3 = islandCls.getDeclaredMethod("publishNotice",
                            noticeTypeCls, String.class, String.class);
                    mPublishNotice3.setAccessible(true);
                }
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
                mIslandAnchorBounds = islandCls.getDeclaredMethod("getAnchorBounds");
                mIslandAnchorBounds.setAccessible(true);
                Class<?> rsCls = Class.forName("com.muoniumplayer.core.rendering.rendersystem.RenderSystem");
                mRenderSystemLayoutWidth = rsCls.getMethod("getLayoutWidth");
                mRenderSystemLayoutHeight = rsCls.getMethod("getLayoutHeight");
            } catch (Throwable ignored) {
            }
        }
    }
}
