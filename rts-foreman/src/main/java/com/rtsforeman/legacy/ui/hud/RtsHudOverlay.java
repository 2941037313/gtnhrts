package com.rtsforeman.legacy.ui.hud;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.LegacyShell;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.client.AutoInputGuard;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.RtsKeyHandler;
import com.rtsforeman.legacy.compat.nei.NeiBridge;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.features.mining.automation.OreMiningController;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.pathing.PathResult;
import com.rtsforeman.legacy.production.execution.ActiveMachineRun;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.ui.glass.AngelicaHudHook;
import com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer;
import com.rtsforeman.legacy.ui.glass.RtsIcons;
import com.rtsforeman.legacy.ui.glass.RtsTrueTypeFont;
import com.rtsforeman.legacy.ui.glass.UiPrewarmer;
import com.rtsforeman.legacy.ui.glass.UiScaleFrame;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.ui.island.RtsDynamicIsland;
import com.rtsforeman.legacy.ui.screen.Builder3DHud;
import com.rtsforeman.legacy.ui.screen.LiquidCommanderScreen;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.List;

/**
 * 紧凑型高对比度客户端 HUD，用于显示当前活跃的多阶段产线链、导航系统状态，
 * 以及独立的 GTNH-RTS 液态玻璃灵动岛（当 MuoniumPlayer 激活时会自动让出渲染权）。
 */
public final class RtsHudOverlay {
    private static final long NOTICE_TTL_MS = 8000L;
    private static final long HUD_CACHE_TTL_MS = 100L;
    private static final int MAX_VISIBLE_STAGES = 6;
    private static volatile boolean islandRenderedInOverlay = false;

    // 100ms 节流的 HUD 文本行与宽度缓存（当任务或阶段进度变化时立即失效）
    private long lastHudBuildMs;
    private List<Line> cachedLines = java.util.Collections.emptyList();
    private double cachedContentW = 180.0;
    private ProductionJob cachedJobRef;
    private int cachedDoneStages = -1;
    private int cachedRunningStages = -1;
    private int cachedPausedMask = -1;
    private String cachedStepText = "";
    private int cachedProjPending = -1;
    private int cachedProjFailed = -1;
    private boolean cachedAutoBuild;
    private GhostProjection cachedActiveProj;
    private boolean cachedMining;
    private int cachedMinedCount = -1;
    private boolean cachedPathing;
    private int cachedPathIdx = -1;
    private boolean cachedMouseLocked;
    private boolean cachedShowNotice;
    private String cachedNoticeText = "";
    private int cachedMaxCardW = -1;
    private String cachedLangCode = "";

    /** 仅当尚未以明确提示音调发布过时，才将待处理的 HUD 提示排入灵动岛！ */
    public static void drainGlobalToastToIsland(long nowMs) {
        Builder3DHud.GlobalToastBus.ToastEntry entry = Builder3DHud.GlobalToastBus.pollEntry();
        if (entry == null) return;
        String lastTone = MuoniumIslandBridge.getLastPublishedTone();
        long sinceLastMs = nowMs - MuoniumIslandBridge.getLastPublishedAtMs();
        boolean activeNonInfo = RtsDynamicIsland.get().hasActiveNotice(nowMs)
                && lastTone != null && !"info".equals(lastTone);
        if (LayoutPolicy.shouldPublishGlobalToastToIsland(
                entry.message, entry.alreadyOnIsland, activeNonInfo, sinceLastMs)) {
            String resolvedTone = LayoutPolicy.resolveToastTone(entry.tone, entry.message);
            MuoniumIslandBridge.publishNotice("GTNH-RTS", entry.message, resolvedTone);
        }
    }

    /** 在 HUDCaching 合成完成后由 Angelica 2.2+ 的 {@code ClientEventType.POST_RENDER_HUD} 调用。 */
    public static void onAngelicaPostRenderHud() {
        if (!LegacyShell.OLD_HUD) return; // S2 屏蔽: 旧 HUD / 灵动岛不画、不预热 GPU
        if (!UiPrewarmer.isGpuPrewarmComplete()) {
            UiPrewarmer.tickGpuUploadBudgeted(1_500_000L);
        }
        if (islandRenderedInOverlay) {
            islandRenderedInOverlay = false;
            return;
        }
        if (!RtsConfig.showHud) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.gameSettings.showDebugInfo || mc.currentScreen != null) return;
        drainGlobalToastToIsland(System.currentTimeMillis());
        RtsDynamicIsland.get().renderHud(mc, false);
    }

    /**
     * 当 {@link LiquidCommanderScreen} 打开时，隐藏原版 Minecraft 底部与中心的杂乱 HUD
     * （快捷栏、生命值、饥饿值、护甲值、经验条、准星），防止其透过 NEI 底部搜索栏
     * 或半透明液态玻璃控制台透出。
     */
    @SubscribeEvent
    public void onRenderOverlayPre(RenderGameOverlayEvent.Pre event) {
        if (!LegacyShell.OLD_HUD) return; // S2 屏蔽
        if (event == null || event.type == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || !(mc.currentScreen instanceof LiquidCommanderScreen)) return;
        switch (event.type) {
            case HOTBAR:
            case HEALTH:
            case FOOD:
            case ARMOR:
            case EXPERIENCE:
            case AIR:
            case JUMPBAR:
            case HEALTHMOUNT:
            case CROSSHAIRS:
            case BOSSHEALTH:
                event.setCanceled(true);
                break;
            default:
                break;
        }
    }

    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (!LegacyShell.OLD_HUD) return; // S2 屏蔽
        if (event.type != RenderGameOverlayEvent.ElementType.TEXT) return;
        if (!UiPrewarmer.isGpuPrewarmComplete()) {
            UiPrewarmer.tickGpuUploadBudgeted(1_500_000L);
        }
        if (!RtsConfig.showHud) return;

        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.gameSettings.showDebugInfo) return;

        long now = System.currentTimeMillis();
        // 玩家处于世界中时，将全局 HUD 提示排入灵动岛（保留 err/ok/warn 提示色调！）
        if (mc.currentScreen == null) {
            drainGlobalToastToIsland(now);
        }

        // 渲染独立的液态玻璃灵动岛（当 Angelica HUDCaching 钩子接管渲染通道，或安装了 MuoniumPlayer 时跳过）
        if (!AngelicaHudHook.isHudCacheOverrideActive() && mc.currentScreen == null) {
            islandRenderedInOverlay = true;
            RtsDynamicIsland.get().renderHud(mc, false);
        }

        if (mc.currentScreen instanceof LiquidCommanderScreen) return;
        if (com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController.get().isEnabled()) return;

        ProductionJob job = TaskManager.get().getActiveJob();
        GhostProjection activeProj = TaskManager.get().getActiveProjection();
        int projPending = ProjectionManager.get().countPendingOrActive();
        int projFailed = ProjectionManager.get().countFailed();
        OreMiningController miner = MiningManager.get().getMiner();
        boolean mining = miner.isActive();
        NavigationEngine navigation = NavigationEngine.get();
        boolean pathing = navigation.isBusy();

        var puzzle = com.rtsforeman.legacy.features.lootgames.PuzzleController.get();
        String notice = puzzle.running() ? puzzle.status() : TaskManager.get().getLastNotice();
        boolean showRecentNotice = puzzle.running() || !notice.isEmpty()
                && (now - TaskManager.get().getLastNoticeTimeMs()) < NOTICE_TTL_MS;

        if (job == null && activeProj == null && projPending == 0 && !mining && !pathing && !showRecentNotice) {
            return;
        }

        int done = job != null ? job.getCompletedStageCount() : 0;
        int running = job != null ? job.getRunningMachineCount() : 0;
        int pausedMask = job == null ? 0
                : ((job.isUserPaused() ? 1 : 0) | (job.isFurnaceSuspended() ? 2 : 0) | (job.isFurnaceReadyForResume() ? 4 : 0));
        String stepText = job != null ? job.getCurrentStepText() : "";
        boolean autoBuild = ProjectionManager.get().isAutoBuildEnabled();
        int minedCount = mining ? miner.getMinedCount() : 0;
        int pathIdx = pathing ? navigation.getCurrentPathIndex() : -1;
        boolean mouseLocked = AutoInputGuard.isMouseLocked(mc);

        // 停靠在右下角的简洁紧凑 Hi-DPI TRM-UI 任务遥测卡片
        UiScaleFrame.begin(mc);
        try {
            int vw = (int) Math.round(UiScaleFrame.width());
            int vh = (int) Math.round(UiScaleFrame.height());
            RtsTheme.Palette pal = RtsTheme.resolvedPalette();
            RtsTrueTypeFont fHead = RtsTrueTypeFont.bold(12.5f);
            RtsTrueTypeFont fBody = RtsTrueTypeFont.regular(11.5f);
            RtsTrueTypeFont fFoot = RtsTrueTypeFont.regular(10.0f);
            int maxCardW = Math.max(160, Math.min(340, Math.min(vw - 24, Math.max(240, vw / 3))));

            String activeLang = RtsI18n.activeLanguageCode();
            boolean cacheHit = !cachedLines.isEmpty()
                    && (now - lastHudBuildMs) < HUD_CACHE_TTL_MS
                    && activeLang.equals(cachedLangCode)
                    && cachedJobRef == job
                    && cachedDoneStages == done
                    && cachedRunningStages == running
                    && cachedPausedMask == pausedMask
                    && stepText.equals(cachedStepText)
                    && cachedProjPending == projPending
                    && cachedProjFailed == projFailed
                    && cachedAutoBuild == autoBuild
                    && cachedActiveProj == activeProj
                    && cachedMining == mining
                    && cachedMinedCount == minedCount
                    && cachedPathing == pathing
                    && cachedPathIdx == pathIdx
                    && cachedMouseLocked == mouseLocked
                    && cachedShowNotice == showRecentNotice
                    && (!showRecentNotice || notice.equals(cachedNoticeText))
                    && cachedMaxCardW == maxCardW;

            if (!cacheHit) {
                List<Line> built = buildHudLines(job, done, running, activeProj, projPending, projFailed, autoBuild,
                        miner, mining, minedCount, navigation, pathing, mouseLocked, showRecentNotice, notice);
                double contentW = Math.min(200.0, Math.max(120.0, maxCardW - 26.0));
                for (int i = 0; i < built.size(); i++) {
                    RtsTrueTypeFont fn = i == 0 ? fHead : (i == built.size() - 1 ? fFoot : fBody);
                    contentW = Math.max(contentW, Math.min(maxCardW - 26.0, fn.width(built.get(i).text)));
                }
                cachedLines = built;
                cachedContentW = contentW;
                lastHudBuildMs = now;
                cachedJobRef = job;
                cachedDoneStages = done;
                cachedRunningStages = running;
                cachedPausedMask = pausedMask;
                cachedStepText = stepText;
                cachedProjPending = projPending;
                cachedProjFailed = projFailed;
                cachedAutoBuild = autoBuild;
                cachedActiveProj = activeProj;
                cachedMining = mining;
                cachedMinedCount = minedCount;
                cachedPathing = pathing;
                cachedPathIdx = pathIdx;
                cachedMouseLocked = mouseLocked;
                cachedShowNotice = showRecentNotice;
                cachedNoticeText = showRecentNotice ? notice : "";
                cachedMaxCardW = maxCardW;
                cachedLangCode = activeLang;
            }

            List<Line> lines = cachedLines;
            // 动态反射探测 WAILA 是否加载并停靠于右下角（GTNH 2.9.0 默认布局），按需抬高 HUD 卡片底部边距避免遮挡
            boolean avoidWailaBottomRight = detectWailaDockedBottomRight();
            int[] bounds = LayoutPolicy.computeCardBounds(vw, vh, lines.size(), cachedContentW, avoidWailaBottomRight);
            int cx = bounds[0];
            int cy = bounds[1];
            int cardW = bounds[2];
            int cardH = bounds[3];
            int visibleCount = bounds[4];
            int lineH = 16;

            int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.92f : 0.96f);
            int border = pal.dark ? pal.trmHairline() : pal.trmLine();
            LiquidGlassRenderer.drawSdfPanel(cx, cy, cardW, cardH, 12.0, bg, bg, border, 1.0f,
                    pal.dark ? 0.42f : 0.22f, 16.0f, 5.0f, 0f, -1f);
            LiquidGlassRenderer.drawRoundedRect(cx + 3.0, cy + 10.0, 2.5, Math.max(12.0, cardH - 20.0), 1.25, pal.accent);

            int ty = cy + 9;
            float maxTextW = Math.max(80.0f, cardW - 24.0f);
            if (visibleCount >= lines.size()) {
                for (int i = 0; i < lines.size(); i++) {
                    Line l = lines.get(i);
                    RtsTrueTypeFont fn = i == 0 ? fHead : (i == lines.size() - 1 ? fFoot : fBody);
                    int col = mapHudLineColor(l.color, i == 0, i == lines.size() - 1, pal);
                    fn.draw(fn.trim(l.text, maxTextW), cx + 12.0, ty, col);
                    ty += lineH;
                }
            } else {
                // 矮视口保护：始终保留标题行 + 尽可能多可容纳的正文行 + 底栏
                int bodyBudget = Math.max(0, visibleCount - 2);
                Line head = lines.get(0);
                fHead.draw(fHead.trim(head.text, maxTextW), cx + 12.0, ty, mapHudLineColor(head.color, true, false, pal));
                ty += lineH;
                for (int i = 1; i <= bodyBudget && i < lines.size() - 1; i++) {
                    Line l = lines.get(i);
                    fBody.draw(fBody.trim(l.text, maxTextW), cx + 12.0, ty, mapHudLineColor(l.color, false, false, pal));
                    ty += lineH;
                }
                Line foot = lines.get(lines.size() - 1);
                fFoot.draw(fFoot.trim(foot.text, maxTextW), cx + 12.0, ty, mapHudLineColor(foot.color, false, true, pal));
            }
        } finally {
            UiScaleFrame.end();
        }
    }

    private static List<Line> buildHudLines(ProductionJob job, int done, int running,
                                            GhostProjection activeProj,
                                            int projPending, int projFailed, boolean autoOn,
                                            OreMiningController miner, boolean mining, int minedCount,
                                            NavigationEngine navigation, boolean pathing,
                                            boolean mouseLocked, boolean showRecentNotice, String notice) {
        List<Line> lines = new ArrayList<>();
        if (com.rtsforeman.legacy.features.lootgames.PuzzleController.get().running()) {
            lines.add(new Line(notice, 0xFF55E0FF));
            lines.add(new Line("[" + RtsKeyHandler.keyLabel(RtsKeyHandler.KEY_PRODUCE_HOVER, "K")
                    + RtsI18n.zhEn("] 停止   [", "] Stop   [")
                    + RtsKeyHandler.keyLabel(RtsKeyHandler.KEY_PUZZLE_HINTS, "L")
                    + RtsI18n.zhEn("] 棋盘提示", "] Board hints"), 0xFF8899AA));
            return lines;
        }
        lines.add(new Line(RtsI18n.tr("hud.gtnhrts.title", "GTNH RTS Commander"), 0xFF55E0FF));

        if (projPending > 0 || projFailed > 0) {
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.projections",
                    "Projections: %d pending%s (%s)",
                    projPending,
                    projFailed > 0 ? RtsI18n.trf("hud.gtnhrts.projections_failed", ", %d failed", projFailed) : "",
                    autoOn ? RtsI18n.tr("gtnhrts.on", "ON") : RtsI18n.tr("gtnhrts.paused", "PAUSED")),
                    0xFF55E8FF));
            if (activeProj != null) {
                lines.add(new Line(RtsI18n.trf("hud.gtnhrts.projection_active",
                        "Building: %s @(%d,%d,%d)",
                        activeProj.itemKey.displayName, activeProj.pos.x, activeProj.pos.y, activeProj.pos.z),
                        0xFF66FFAA));
            }
        }

        if (job != null) {
            ProductionPlan plan = job.getPlan();
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.target", "Target: %dx %s",
                    plan.targetCount, plan.target.displayName), 0xFFFFD859));
            String stopKey = RtsKeyHandler.stopAllKeyLabel();
            String stepLabel = job.isFurnaceReadyForResume()
                    ? RtsI18n.zhEn("烧制已完成 · 按 [" + stopKey + "] 继续",
                            "Smelting ready · Press [" + stopKey + "] to resume")
                    : (job.isFurnaceSuspended()
                    ? (RtsI18n.zhEn("等待烧制中 · ", "Waiting for furnace · ") + job.getCurrentStepText())
                    : (job.isUserPaused()
                    ? RtsI18n.zhEn("已暂停 · 按 [" + stopKey + "] 继续",
                            "Paused · Press [" + stopKey + "] to resume")
                    : job.getCurrentStepText()));
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.action", "Action: %s",
                    stepLabel), job.isPausedOrSuspended() ? 0xFFFFAA44 : 0xFFFFFFFF));

            int total = plan.stages.size();
            String progLine = RtsI18n.trf("hud.gtnhrts.progress", "Progress: %d/%d done", done, total)
                    + (running > 0 ? RtsI18n.trf("hud.gtnhrts.progress_parallel", "  |  %d running in parallel", running) : "");
            lines.add(new Line(progLine, 0xFF66EEFF));

            // 优先展示运行中的并行机器，再展示后续即将执行的待定阶段
            int shown = 0;
            String runTag = RtsI18n.tr("hud.gtnhrts.run_tag", "[RUN]");
            for (ActiveMachineRun run : job.getRunningRunsSnapshot()) {
                if (shown >= MAX_VISIBLE_STAGES) break;
                lines.add(new Line(runTag + " " + run.shortLabel(), 0xFF55FFAA));
                shown++;
            }
            for (int i = 0; i < total && shown < MAX_VISIBLE_STAGES; i++) {
                if (job.isStageCompleted(i) || job.isStageRunning(i)) continue;
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                String where = s.station != null ? s.station.displayName : RtsI18n.tr("gui.gtnhrts.badge.inv2x2", "2x2");
                lines.add(new Line("[  ] #" + (i + 1) + " " + where + " -> "
                        + s.expectedOutputCount + "x " + s.recipe.primaryOutput.displayName, 0xFFBBBBBB));
                shown++;
            }
            int remaining = total - done - running;
            if (remaining > Math.max(0, MAX_VISIBLE_STAGES - running)) {
                lines.add(new Line(RtsI18n.trf("hud.gtnhrts.more_pending", "  ... +%d pending stage(s)", remaining), 0xFF999999));
            }
            if (plan.baseResourcesUsed != null && !plan.baseResourcesUsed.isEmpty()) {
                int stockTypes = plan.baseResourcesUsed.size();
                lines.add(new Line(RtsI18n.trf("hud.gtnhrts.ready_stock_header",
                        "Ready Stock (%d type(s)):", stockTypes), 0xFF66EEFF));
                int maxShownStock = 3;
                int shownStock = 0;
                for (java.util.Map.Entry<ItemKey, Integer> se : plan.baseResourcesUsed.entrySet()) {
                    if (shownStock >= maxShownStock) break;
                    ItemKey ik = se.getKey();
                    int qty = se.getValue() != null ? se.getValue().intValue() : 0;
                    if (ik != null && qty > 0) {
                        lines.add(new Line("  \u2713 " + qty + "x " + ik.displayName, 0xFF55FFAA));
                        shownStock++;
                    }
                }
                if (stockTypes > shownStock) {
                    lines.add(new Line(RtsI18n.trf("hud.gtnhrts.ready_stock_more",
                            "  + %d more type(s)...", stockTypes - shownStock), 0xFF999999));
                }
            }
        } else if (mining) {
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.oresim_miner", "Auto Mining: %s", miner.getStatusText()), 0xFF63F08A));
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.oresim_mined", "Mined: %d ore block(s)", minedCount), 0xFFFFD859));
        } else if (showRecentNotice) {
            lines.add(new Line(notice, 0xFFEAEAEA));
        }

        if (pathing) {
            PathResult p = navigation.getCurrentPath();
            String nodes = p != null ? (" (" + navigation.getCurrentPathIndex() + "/" + p.length() + ")") : "";
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.navigation", "Navigation: %s%s",
                    RtsI18n.navigationState(navigation.getState()), nodes), 0xFF88D4FF));
        }

        if (mouseLocked) {
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.mouse_locked_dyn",
                    "Mouse Locked (Auto) - Press [%s] to Stop",
                    RtsKeyHandler.stopAllKeyLabel()), 0xFFFFAA44));
        }

        lines.add(new Line(RtsI18n.trf("hud.gtnhrts.hotkeys_dyn",
                "[%s] 3D  [%s] Console  [%s] Radar  [%s] Stop  [%s] HUD",
                RtsKeyHandler.builderKeyLabel(),
                RtsKeyHandler.openRtsKeyLabel(),
                RtsKeyHandler.openOreSimKeyLabel(),
                RtsKeyHandler.stopAllKeyLabel(),
                RtsKeyHandler.toggleHudKeyLabel()), 0xFF8899AA));
        return lines;
    }

    /**
     * 纯 Java 无头安全（headless-safe）的布局与白名单策略辅助类（零 {@code net.minecraft.*} 引用）。
     */
    public static final class LayoutPolicy {
        private LayoutPolicy() {}

        /**
         * 判断 WAILA 是否停靠在右下角区域（GTNH 2.9.0 默认 {@code posX=10000, posY=10000}）。
         * 当 WAILA 未加载时返回 {@code false}；当 WAILA 处于右下象限且可见时返回 {@code true}。
         */
        public static boolean isWailaDockedBottomRight(boolean wailaDetected,
                                                       boolean wailaVisible,
                                                       int wailaPosX,
                                                       int wailaPosY) {
            if (!wailaDetected || !wailaVisible) return false;
            // WAILA 归一化坐标范围 0..10000，X/Y 同时 >= 5500 表示停靠在屏幕右下象限
            return wailaPosX >= 5500 && wailaPosY >= 5500;
        }

        /**
         * 计算经视口边界钳制且默认避让 GTNH 2.9.0 右下角 WAILA 提示框的 HUD 卡片几何参数
         * {@code [cx, cy, cardW, cardH, visibleLineCount]}。
         */
        public static int[] computeCardBounds(int vw, int vh, int lineCount, double contentW) {
            return computeCardBounds(vw, vh, lineCount, contentW, true);
        }

        /**
         * 计算经视口边界钳制后的右侧 HUD 卡片几何参数 {@code [cx, cy, cardW, cardH, visibleLineCount]}。
         * 当 {@code avoidBottomRightWaila == true} 时自动抬高底部安全边距（避让右下角 WAILA 浮窗）
         * 并保护顶部小地图安全区（避让右上角 JourneyMap），确保即使在窄窗口或矮窗口下也绝不重叠或溢出边缘。
         */
        public static int[] computeCardBounds(int vw, int vh, int lineCount, double contentW,
                                              boolean avoidBottomRightWaila) {
            int safeVw = Math.max(180, vw);
            int safeVh = Math.max(120, vh);
            int maxCardW = Math.max(160, Math.min(340, Math.min(safeVw - 24, Math.max(240, safeVw / 3))));
            int cardW = Math.max(160, Math.min(maxCardW, (int) Math.ceil(contentW) + 26));
            int lineH = 16;
            int bottomMargin;
            int topSafe;
            if (avoidBottomRightWaila && safeVh >= 480) {
                // 标准视口且需避让右下角 WAILA：将卡片锚定至右侧中腰带（底部预留 >=34%，顶部预留 >=29.5% 避让右上角 JourneyMap 小地图）
                bottomMargin = Math.max(180, (int) Math.round(safeVh * 0.34));
                topSafe = Math.max(56, (int) Math.round(safeVh * 0.295));
            } else if (avoidBottomRightWaila && safeVh >= 320) {
                // 中等高度视口且需避让右下角 WAILA：适度抬高底边距并保留基础顶边距
                bottomMargin = Math.max(110, (int) Math.round(safeVh * 0.30));
                topSafe = 56;
            } else {
                // 未开启/无需避让 WAILA 或超矮窗口：采用紧凑上下安全边距
                bottomMargin = safeVh >= 280 ? 54 : 12;
                topSafe = safeVh >= 240 ? 56 : 12;
            }
            int maxCardH = Math.max(20 + 2 * lineH, safeVh - topSafe - bottomMargin);
            int maxLines = Math.max(2, (maxCardH - 20) / lineH);
            int visibleLines = Math.max(1, Math.min(lineCount, maxLines));
            int cardH = 14 + visibleLines * lineH + 6;
            int cx = Math.max(12, safeVw - cardW - 14);
            int cy = Math.max(topSafe, safeVh - cardH - bottomMargin);
            return new int[] { cx, cy, cardW, cardH, visibleLines };
        }

        /**
         * 打开 GUI 界面时显示灵动岛的严格白名单判定：
         * 仅允许在原版聊天栏、原版暂停菜单，或隐藏了 NEI 的原版背包界面上显示。
         */
        public static boolean shouldSuppressForGui(boolean guiIsNull, boolean isChat, boolean isPauseMenu,
                                                   boolean isVanillaInventory, boolean neiVisible) {
            if (guiIsNull) return true;
            if (isChat || isPauseMenu) return false;
            if (isVanillaInventory) return neiVisible;
            return true;
        }

        /**
         * 防止当某条提示已经发布至灵动岛（或在同一 tick 窗口内刚刚发布过 {@code "err"}/{@code "ok"}/{@code "warn"}
         * 等非 info 通知）时，被 {@link RtsHudOverlay} 重复以 {@code "info"} 级别再次发布。
         */
        public static boolean shouldPublishGlobalToastToIsland(String message,
                                                               boolean alreadyOnIsland,
                                                               boolean islandHasActiveNonInfoNotice,
                                                               long msSinceLastIslandPublish) {
            if (message == null || message.trim().isEmpty()) return false;
            if (alreadyOnIsland) return false;
            if (islandHasActiveNonInfoNotice && msSinceLastIslandPublish >= 0L && msSinceLastIslandPublish < 600L) {
                return false;
            }
            return true;
        }

        public static String resolveToastTone(String explicitTone, String message) {
            if (explicitTone != null && !explicitTone.isEmpty() && !"info".equals(explicitTone)) {
                return explicitTone;
            }
            if (message != null) {
                String lo = message.toLowerCase(java.util.Locale.ROOT);
                if (message.contains("失败") || message.contains("错误") || message.contains("急停")
                        || message.contains("超时")
                        || lo.contains("fail") || lo.contains("error") || lo.contains("cannot")
                        || lo.contains("timeout") || lo.contains("emergency")) {
                    return "err";
                }
                if (message.contains("缺少") || message.contains("暂停") || message.contains("不足")
                        || message.contains("警告") || message.contains("停止") || message.contains("取消")
                        || lo.contains("missing") || lo.contains("warn") || lo.contains("pause")
                        || lo.contains("stop") || lo.contains("cancel") || lo.contains("lack")
                        || lo.contains("insufficient")) {
                    return "warn";
                }
                if (message.contains("已完成") || message.contains("成功") || message.contains("已恢复")
                        || message.contains("已启动") || message.contains("已加入")
                        || lo.contains("complete") || lo.contains("done") || lo.contains("success")
                        || lo.contains("start") || lo.contains("queue") || lo.contains("resumed")) {
                    return "ok";
                }
            }
            return "info";
        }
    }

    /** WAILA 反射句柄懒加载状态与字段/方法缓存（软依赖，无硬编译期耦合）。 */
    private static volatile boolean wailaReflectChecked;
    private static volatile boolean wailaPresent;
    private static java.lang.reflect.Field fWailaPosX;
    private static java.lang.reflect.Field fWailaPosY;
    private static java.lang.reflect.Method mWailaIsOverlayVisible;

    /**
     * 通过双重检查锁反射读取 WAILA 的 {@code OverlayConfig.posX/posY} 与 {@code OverlayRenderer.isOverlayVisible()}，
     * 实时判断当前客户端右下角是否正显示 WAILA 浮窗；反射读取异常时保守返回 {@code true} 以优先避免遮挡。
     */
    private static boolean detectWailaDockedBottomRight() {
        if (!wailaReflectChecked) {
            synchronized (RtsHudOverlay.class) {
                if (!wailaReflectChecked) {
                    try {
                        Class<?> cfgCls = Class.forName("mcp.mobius.waila.overlay.OverlayConfig");
                        fWailaPosX = cfgCls.getField("posX");
                        fWailaPosY = cfgCls.getField("posY");
                        try {
                            Class<?> renCls = Class.forName("mcp.mobius.waila.overlay.OverlayRenderer");
                            mWailaIsOverlayVisible = renCls.getMethod("isOverlayVisible");
                        } catch (Throwable ignored) {}
                        wailaPresent = true;
                    } catch (Throwable ignored) {
                        wailaPresent = false;
                    } finally {
                        wailaReflectChecked = true;
                    }
                }
            }
        }
        if (!wailaPresent) return false;
        try {
            boolean vis = mWailaIsOverlayVisible == null
                    || Boolean.TRUE.equals(mWailaIsOverlayVisible.invoke(null));
            int px = fWailaPosX != null ? fWailaPosX.getInt(null) : 10000;
            int py = fWailaPosY != null ? fWailaPosY.getInt(null) : 10000;
            return LayoutPolicy.isWailaDockedBottomRight(true, vis, px, py);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static int[] computeCardBounds(int vw, int vh, int lineCount, double contentW) {
        return LayoutPolicy.computeCardBounds(vw, vh, lineCount, contentW);
    }

    private static int mapHudLineColor(int legacyColor, boolean isHeader, boolean isFooter, RtsTheme.Palette pal) {
        if (isHeader) return pal.trmAccentText();
        if (isFooter) return pal.muted;
        if (legacyColor == 0xFFFFFFFF || legacyColor == 0xFFEAEAEA || legacyColor == 0xFFBBBBBB) return pal.ink;
        if (legacyColor == 0xFF999999) return pal.muted;
        if (legacyColor == 0xFF55FFAA || legacyColor == 0xFF66FFAA || legacyColor == 0xFF63F08A) return pal.trmOk();
        if (legacyColor == 0xFFFFD859 || legacyColor == 0xFFFFAA44) return pal.trmWarn();
        return pal.dark ? legacyColor : pal.trmAccentText();
    }

    /**
     * 严格白名单：顶部居中的悬浮灵动岛仅允许在原版聊天栏、暂停菜单，或隐藏了 NEI 的原版背包上显示。
     * 所有第三方全屏 Mod GUI（GTNH Planner、BetterQuesting、JourneyMap、魔导手册、
     * AE2/机器容器界面、NEI 配方视图、指挥台、Builder3D）均会自动隐藏灵动岛，绝不遮挡顶部工具栏。
     */
    public static boolean shouldSuppressIslandOnGui(GuiScreen gui) {
        if (gui == null) return LayoutPolicy.shouldSuppressForGui(true, false, false, false, true);
        boolean isChat = gui instanceof net.minecraft.client.gui.GuiChat;
        boolean isPause = gui instanceof net.minecraft.client.gui.GuiIngameMenu;
        boolean isInv = gui instanceof net.minecraft.client.gui.inventory.GuiInventory;
        boolean neiVis = true;
        if (isInv) {
            try {
                neiVis = NeiBridge.isNeiVisible();
            } catch (Throwable ignored) {
                neiVis = true;
            }
        }
        return LayoutPolicy.shouldSuppressForGui(false, isChat, isPause, isInv, neiVis);
    }

    /** 在未安装 MuoniumPlayer 时，于游戏内合规 GUI 界面（聊天、暂停、背包等）上渲染独立的可交互灵动岛。 */
    @SubscribeEvent
    public void onGuiDrawPost(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (!LegacyShell.OLD_HUD) return; // S2 屏蔽
        if (!RtsConfig.showHud || event == null || event.gui == null) return;
        if (shouldSuppressIslandOnGui(event.gui)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        RtsDynamicIsland.get().renderHud(mc, true);
    }

    /** 由 {@code MixinGuiScreen} 在 {@code GuiScreen.handleMouseInput} 头部（HEAD）调用，将鼠标点击路由至灵动岛卡片。 */
    public static boolean handleGuiScreenMouseClick(GuiScreen gui) {
        if (!LegacyShell.OLD_HUD) return false; // S2 屏蔽: 旧灵动岛的 GUI 点击路由
        if (!RtsConfig.showHud || gui == null) return false;
        if (shouldSuppressIslandOnGui(gui)) return false;
        if (!Mouse.getEventButtonState()) return false; // 仅在鼠标按键按下时触发
        int button = Mouse.getEventButton();
        if (button != 0 && button != 1) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || gui.width <= 0 || gui.height <= 0) return false;
        int mcMx = Mouse.getEventX() * gui.width / Math.max(1, mc.displayWidth);
        int mcMy = gui.height - Mouse.getEventY() * gui.height / Math.max(1, mc.displayHeight) - 1;
        return RtsDynamicIsland.get().handleMouseClick(mcMx, mcMy, button);
    }

    private static final class Line {
        final String text;
        final int color;

        Line(String text, int color) {
            this.text = text;
            this.color = color;
        }
    }
}
