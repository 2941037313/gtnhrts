package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Seamless dual-mode bridge between GTNH-RTS and MuoniumPlayer v2.7.1-gtnh.3.
 *
 * <ul>
 *   <li><b>Without MuoniumPlayer</b>: {@link #isMuoniumIslandActive()} returns {@code false};
 *       {@link RtsDynamicIsland} renders an identical standalone Dynamic Island rotating 2 pages
 *       ({@code FPS/Ping/Clock <-> GTNH-RTS Queue/Build/AI}).</li>
 *   <li><b>With MuoniumPlayer installed</b>: {@code MixinMuoniumIslandAmbientStatus} hooks
 *       MuoniumPlayer's {@code IslandAmbientStatus.capture(long)} without modifying MuoniumPlayer's JAR,
 *       suppressing GTNH-RTS's standalone island so ONLY MuoniumPlayer's single Skija Dynamic Island
 *       renders and rotates 3 pages seamlessly:
 *       {@code FPS/Ping/Clock -> Now Playing Music -> GTNH-RTS Queue/Build/AI}.</li>
 * </ul>
 */
public final class MuoniumIslandBridge {

    public enum RotationPage {
        STATUS,
        NOW_PLAYING,
        RTS_QUEUE
    }

    /** Logical carousel slot kinds resolved by {@link #resolveSlotOrder}. */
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
    private static volatile RotationPage lockedPage; // null = auto-rotate
    private static volatile String lastPublishedTone = "info";
    private static volatile long lastPublishedAtMs = 0L;

    // Cached reflection handles into MuoniumPlayer (only initialized when MuoniumPlayer is loaded)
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

    /** True when MuoniumPlayer owns the single shared Dynamic Island on screen. */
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
     * Resolves active Dynamic Island slot order:
     * while any RTS task is running or paused, keeps {@link SlotKind#TASK} pinned first/continuously
     * instead of hiding task progress behind FPS/Clock 50% of the time!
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

    /** Headless-safe check for whether an RTS job/task is currently running or paused/suspended. */
    public static boolean isTaskRunningOrPaused() {
        try {
            TaskManager tm = TaskManager.get();
            if (tm.getActiveJob() != null || tm.hasPausedOrSuspendedJob() || tm.isAutoControlActive()) {
                return true;
            }
            return com.gtnhrts.ai.AiAgentController.get().isBusy();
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
     * Called at HEAD of {@code com.muoniumplayer.core.rendering.IslandAmbientStatus.capture(long)}
     * by our optional late mixin {@code MixinMuoniumIslandAmbientStatus}.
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
        RotationPage page = currentActivePage(now, hasMusic, liveSummary.taskActive || isTaskRunningOrPaused());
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
                // Fallback to status if track disappeared mid-frame
                if (mCaptureStatus != null) {
                    Object snap = mCaptureStatus.invoke(null, now, moving);
                    if (snap != null && !isSnapshotEmpty(snap)) {
                        cir.setReturnValue(snap);
                    }
                }
                return;
            }

            // RotationPage.RTS_QUEUE: inject live GTNH-RTS queue / build / AI telemetry into MuoniumPlayer's island
            if (liveSummary.title == null || liveSummary.title.isEmpty()) {
                return;
            }
            Object snapshot = mDescribeNowPlaying.invoke(null, liveSummary.title, liveSummary.sub, now, moving);
            if (snapshot != null && !isSnapshotEmpty(snapshot)) {
                cir.setReturnValue(snapshot);
            }
        } catch (Throwable ignored) {
            // Never disrupt MuoniumPlayer if an internal signature changed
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

    /** Publishes a priority Dynamic Island toast (to MuoniumPlayer if linked, otherwise standalone). */
    public static void publishNotice(String title, String value, String tone) {
        String safeTone = (tone != null && !tone.isEmpty()) ? tone : "info";
        lastPublishedTone = safeTone;
        lastPublishedAtMs = System.currentTimeMillis();
        try {
            RtsDynamicIsland.get().publishNotice(title, value, safeTone, 2400L);
        } catch (Throwable ignored) {
            // Headless / dedicated-server safe (no LWJGL/GuiScreen on classpath)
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

    /** Official MuoniumPlayer v2.7.1-gtnh.3 DynamicIslandStyle display name by persisted ID (0/2/6/7/8). */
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

    /** Syncs island style ID (0/2/6/7/8) with both GTNH-RTS config and MuoniumPlayer HudConfig if loaded. */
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

    /** Hides MuoniumPlayer's real Dynamic Island while LiquidCommanderScreen owns the surface. */
    public static void notifyPlayerSurfaceBegin() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandBeginTransition);
    }

    /** Prepares MuoniumPlayer's real Dynamic Island to absorb LiquidCommanderScreen on close. */
    public static void notifyPlayerPrepareAbsorb() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandPrepareAbsorb);
    }

    /** Fires MuoniumPlayer's real Dynamic Island 260ms catch bounce when LiquidCommanderScreen finishes closing. */
    public static void notifyPlayerAbsorbImpact() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandAbsorbImpact);
    }

    /** Restores MuoniumPlayer's real Dynamic Island immediately if an external screen interrupts close. */
    public static void notifyPlayerSurfaceCancel() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandCancelTransition);
    }

    /** Queries MuoniumPlayer's live Dynamic Island bounds converted into our UiScaleFrame CSS pixels, or null. */
    public static double[] getLiveIslandBounds() {
        return readMuoniumBounds(mIslandLiveBounds);
    }

    /** Queries MuoniumPlayer's compact Dynamic Island bounds converted into our UiScaleFrame CSS pixels, or null. */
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
                double vw = com.gtnhrts.ui.glass.UiScaleFrame.width();
                double vh = com.gtnhrts.ui.glass.UiScaleFrame.height();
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

    /** Structured live RTS status snapshot used by {@link RtsDynamicIsland} for mode-stable capsule sizing. */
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
        public final double progress;

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, double progress) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, false, progress);
        }

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, boolean taskPaused, double progress) {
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

    /** Builds the deterministic idle summary pair {@code [title, subtitle]} using live bound hotkeys. */
    public static String[] buildIdleRtsSummary() {
        String readyTitle = RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready");
        try {
            String builderKey = com.gtnhrts.client.RtsKeyHandler.builderKeyLabel();
            String openKey = com.gtnhrts.client.RtsKeyHandler.openRtsKeyLabel();
            return new String[] {
                    readyTitle,
                    "[" + builderKey + "] 3D · [" + openKey + "] " + RtsI18n.zhEn("控制台", "Console")
            };
        } catch (Throwable ignored) {
            return new String[] { readyTitle, RtsI18n.zhEn("[G] 3D · [B] 控制台", "[G] 3D · [B] Console") };
        }
    }

    /** Captures live RTS status, operational mode, progress, and idle baseline in a single pass. */
    public static RtsSummarySnapshot captureLiveRtsSummary() {
        String[] idle = buildIdleRtsSummary();
        try {
            CraftingUiApi.ActiveJobSnapshot job = RtsUiApi.crafting().getActiveJob();
            if (job != null && job.active) {
                int pct = job.totalStages > 0 ? Math.min(100, (job.completedStages * 100) / job.totalStages) : 0;
                double progress = job.totalStages > 0 ? Math.min(1.0, (double) job.completedStages / job.totalStages) : 0.0;
                boolean paused = job.isPausedOrSuspended();
                String title = "[RTS] " + trim(job.targetName, 16) + " x" + job.targetCount;
                String sub;
                if (job.furnaceReadyForResume) {
                    String stopKey = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
                    sub = RtsI18n.zhEn("烧制完成 · 按[" + stopKey + "]继续", "Smelting Done · Press [" + stopKey + "]");
                } else if (job.furnaceSuspended) {
                    sub = RtsI18n.zhEn("等待烧制 ", "Smelting ") + pct + "% " + job.completedStages + "/" + job.totalStages;
                } else if (job.userPaused) {
                    sub = RtsI18n.zhEn("已暂停 ", "Paused ") + pct + "% " + job.completedStages + "/" + job.totalStages;
                } else {
                    sub = pct + "% " + job.completedStages + "/" + job.totalStages
                            + (job.runningMachineCount > 0
                            ? RtsI18n.zhEn(" · 并行" + job.runningMachineCount + "台", " · " + job.runningMachineCount + " parallel")
                            : "");
                }
                return new RtsSummarySnapshot(title, sub, idle[0], idle[1],
                        RtsSummarySnapshot.MODE_CRAFTING, true, paused, progress);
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
                String openKey = com.gtnhrts.client.RtsKeyHandler.openRtsKeyLabel();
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
     * Builds the concise 2-part live status pair {@code [title, subtitle]} from real {@link RtsUiApi}.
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
