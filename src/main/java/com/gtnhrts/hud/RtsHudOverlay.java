package com.gtnhrts.hud;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.theme.RtsTheme;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.List;

/**
 * Compact, high-contrast client HUD showing the active multi-stage production chain, Baritone status,
 * and the standalone GTNH-RTS Liquid Glass Dynamic Island (which yields automatically whenever MuoniumPlayer is active).
 */
public final class RtsHudOverlay {
    private static final long NOTICE_TTL_MS = 8000L;
    private static final long HUD_CACHE_TTL_MS = 100L;
    private static final int MAX_VISIBLE_STAGES = 6;
    private static volatile boolean islandRenderedInOverlay = false;

    // 100ms throttled HUD line & width cache (invalidated immediately when job or stage progress changes)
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
    private com.gtnhrts.projection.GhostProjection cachedActiveProj;
    private boolean cachedMining;
    private int cachedMinedCount = -1;
    private boolean cachedPathing;
    private int cachedPathIdx = -1;
    private boolean cachedMouseLocked;
    private boolean cachedShowNotice;
    private String cachedNoticeText = "";
    private int cachedMaxCardW = -1;
    private String cachedLangCode = "";

    /** Drains pending HUD toast to Dynamic Island ONLY when not already published with an explicit tone! */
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

    /** Invoked by Angelica 2.2+ {@code ClientEventType.POST_RENDER_HUD} after HUDCaching composite. */
    public static void onAngelicaPostRenderHud() {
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
     * Suppresses vanilla Minecraft bottom/center HUD clutter (hotbar, hearts, hunger, armor, XP, crosshair)
     * while {@link LiquidCommanderScreen} is open so it never bleeds through behind NEI's bottom search bar
     * or our translucent Liquid Glass console.
     */
    @SubscribeEvent
    public void onRenderOverlayPre(RenderGameOverlayEvent.Pre event) {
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
        if (event.type != RenderGameOverlayEvent.ElementType.TEXT) return;
        if (!UiPrewarmer.isGpuPrewarmComplete()) {
            UiPrewarmer.tickGpuUploadBudgeted(1_500_000L);
        }
        if (!RtsConfig.showHud) return;

        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.gameSettings.showDebugInfo) return;

        long now = System.currentTimeMillis();
        // Drain global HUD toasts to Dynamic Island whenever player is in-world (preserving err/ok/warn tones!)
        if (mc.currentScreen == null) {
            drainGlobalToastToIsland(now);
        }

        // Render standalone Liquid Glass Dynamic Island (skips when Angelica HUDCaching hook owns the pass, or when MuoniumPlayer is installed)
        if (!AngelicaHudHook.isHudCacheOverrideActive() && mc.currentScreen == null) {
            islandRenderedInOverlay = true;
            RtsDynamicIsland.get().renderHud(mc, false);
        }

        if (mc.currentScreen instanceof LiquidCommanderScreen) return;
        if (com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().isEnabled()) return;

        ProductionJob job = TaskManager.get().getActiveJob();
        com.gtnhrts.projection.GhostProjection activeProj = TaskManager.get().getActiveProjection();
        int projPending = com.gtnhrts.projection.ProjectionManager.get().countPendingOrActive();
        int projFailed = com.gtnhrts.projection.ProjectionManager.get().countFailed();
        com.gtnhrts.oresim.miner.BaritoneOreMiner miner = com.gtnhrts.oresim.OreSimManager.get().getMiner();
        boolean mining = miner.isActive();
        BaritoneEngine baritone = BaritoneEngine.get();
        boolean pathing = baritone.isBusy();

        String notice = TaskManager.get().getLastNotice();
        boolean showRecentNotice = !notice.isEmpty()
                && (now - TaskManager.get().getLastNoticeTimeMs()) < NOTICE_TTL_MS;

        if (job == null && activeProj == null && projPending == 0 && !mining && !pathing && !showRecentNotice) {
            return;
        }

        int done = job != null ? job.getCompletedStageCount() : 0;
        int running = job != null ? job.getRunningMachineCount() : 0;
        int pausedMask = job == null ? 0
                : ((job.isUserPaused() ? 1 : 0) | (job.isFurnaceSuspended() ? 2 : 0) | (job.isFurnaceReadyForResume() ? 4 : 0));
        String stepText = job != null ? job.getCurrentStepText() : "";
        boolean autoBuild = com.gtnhrts.projection.ProjectionManager.get().isAutoBuildEnabled();
        int minedCount = mining ? miner.getMinedCount() : 0;
        int pathIdx = pathing ? baritone.getCurrentPathIndex() : -1;
        boolean mouseLocked = com.gtnhrts.client.AutoInputGuard.isMouseLocked(mc);

        // Sleek, compact Hi-DPI TRM-UI task telemetry card docked cleanly in bottom-right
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
                        miner, mining, minedCount, baritone, pathing, mouseLocked, showRecentNotice, notice);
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
            int[] bounds = LayoutPolicy.computeCardBounds(vw, vh, lines.size(), cachedContentW);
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
                // Short viewport safeguard: always keep header + as many body lines as fit + footer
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
                                            com.gtnhrts.projection.GhostProjection activeProj,
                                            int projPending, int projFailed, boolean autoOn,
                                            com.gtnhrts.oresim.miner.BaritoneOreMiner miner, boolean mining, int minedCount,
                                            BaritoneEngine baritone, boolean pathing,
                                            boolean mouseLocked, boolean showRecentNotice, String notice) {
        List<Line> lines = new ArrayList<>();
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

            // Show active parallel machines first, then next upcoming pending stages
            int shown = 0;
            String runTag = RtsI18n.tr("hud.gtnhrts.run_tag", "[RUN]");
            for (com.gtnhrts.execution.ActiveMachineRun run : job.getRunningRunsSnapshot()) {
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
                for (java.util.Map.Entry<com.gtnhrts.recipe.ItemKey, Integer> se : plan.baseResourcesUsed.entrySet()) {
                    if (shownStock >= maxShownStock) break;
                    com.gtnhrts.recipe.ItemKey ik = se.getKey();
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
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.oresim_miner", "OreSim Miner: %s", miner.getStatusText()), 0xFF63F08A));
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.oresim_mined", "Mined: %d ore block(s)", minedCount), 0xFFFFD859));
        } else if (showRecentNotice) {
            lines.add(new Line(notice, 0xFFEAEAEA));
        }

        if (pathing) {
            PathResult p = baritone.getCurrentPath();
            String nodes = p != null ? (" (" + baritone.getCurrentPathIndex() + "/" + p.length() + ")") : "";
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.baritone", "Baritone: %s%s",
                    RtsI18n.baritoneState(baritone.getState()), nodes), 0xFF88D4FF));
        }

        if (mouseLocked) {
            lines.add(new Line(RtsI18n.trf("hud.gtnhrts.mouse_locked_dyn",
                    "Mouse Locked (Auto) - Press [%s] to Stop",
                    RtsKeyHandler.stopAllKeyLabel()), 0xFFFFAA44));
        }

        lines.add(new Line(RtsI18n.trf("hud.gtnhrts.hotkeys_dyn",
                "[%s] 3D  [%s] Console  [%s] OreSim  [%s] Stop  [%s] HUD",
                RtsKeyHandler.builderKeyLabel(),
                RtsKeyHandler.openRtsKeyLabel(),
                RtsKeyHandler.openOreSimKeyLabel(),
                RtsKeyHandler.stopAllKeyLabel(),
                RtsKeyHandler.toggleHudKeyLabel()), 0xFF8899AA));
        return lines;
    }

    /**
     * Pure-Java headless-safe layout &amp; whitelist policy helpers (zero {@code net.minecraft.*} references).
     */
    public static final class LayoutPolicy {
        private LayoutPolicy() {}

        /**
         * Computes viewport-clamped bottom-right HUD card geometry {@code [cx, cy, cardW, cardH, visibleLineCount]}.
         * Guarantees the card never overflows left/right/top/bottom edges even on narrow or short windows.
         */
        public static int[] computeCardBounds(int vw, int vh, int lineCount, double contentW) {
            int safeVw = Math.max(180, vw);
            int safeVh = Math.max(120, vh);
            int maxCardW = Math.max(160, Math.min(340, Math.min(safeVw - 24, Math.max(240, safeVw / 3))));
            int cardW = Math.max(160, Math.min(maxCardW, (int) Math.ceil(contentW) + 26));
            int lineH = 16;
            int bottomMargin = safeVh >= 280 ? 54 : 12;
            int topSafe = safeVh >= 240 ? 56 : 12;
            int maxCardH = Math.max(20 + 2 * lineH, safeVh - topSafe - bottomMargin);
            int maxLines = Math.max(2, (maxCardH - 20) / lineH);
            int visibleLines = Math.max(1, Math.min(lineCount, maxLines));
            int cardH = 14 + visibleLines * lineH + 6;
            int cx = Math.max(12, safeVw - cardW - 14);
            int cy = Math.max(topSafe, safeVh - cardH - bottomMargin);
            return new int[] { cx, cy, cardW, cardH, visibleLines };
        }

        /**
         * Strict whitelist decision for Dynamic Island display over an open GUI screen:
         * allowed ONLY over vanilla Chat, vanilla Pause Menu, or vanilla Inventory when NEI is hidden.
         */
        public static boolean shouldSuppressForGui(boolean guiIsNull, boolean isChat, boolean isPauseMenu,
                                                   boolean isVanillaInventory, boolean neiVisible) {
            if (guiIsNull) return true;
            if (isChat || isPauseMenu) return false;
            if (isVanillaInventory) return neiVisible;
            return true;
        }

        /**
         * Prevents {@link RtsHudOverlay} from re-publishing a toast as {@code "info"} when it was already
         * published to the Dynamic Island (or when a non-info notice {@code "err"}/{@code "ok"}/{@code "warn"}
         * was just published within the same tick window).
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
     * Strict whitelist: the floating top-center Dynamic Island is ONLY allowed over vanilla Chat, Pause Menu,
     * or vanilla Inventory when NEI is hidden. All third-party fullscreen Mod GUIs (GTNH Planner, BetterQuesting,
     * JourneyMap, Thaumonomicon, AE2/machine containers, NEI recipe views, Commander, Builder3D) automatically
     * suppress the island so it never overlaps any top toolbar.
     */
    public static boolean shouldSuppressIslandOnGui(GuiScreen gui) {
        if (gui == null) return LayoutPolicy.shouldSuppressForGui(true, false, false, false, true);
        boolean isChat = gui instanceof net.minecraft.client.gui.GuiChat;
        boolean isPause = gui instanceof net.minecraft.client.gui.GuiIngameMenu;
        boolean isInv = gui instanceof net.minecraft.client.gui.inventory.GuiInventory;
        boolean neiVis = true;
        if (isInv) {
            try {
                neiVis = com.gtnhrts.nei.NeiBridge.isNeiVisible();
            } catch (Throwable ignored) {
                neiVis = true;
            }
        }
        return LayoutPolicy.shouldSuppressForGui(false, isChat, isPause, isInv, neiVis);
    }

    /** Renders the standalone interactive Dynamic Island on in-game GUI screens (Chat, Pause, Inventory, etc.) when MuoniumPlayer is absent. */
    @SubscribeEvent
    public void onGuiDrawPost(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (!RtsConfig.showHud || event == null || event.gui == null) return;
        if (shouldSuppressIslandOnGui(event.gui)) return;
        if (MuoniumIslandBridge.isMuoniumIslandActive()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        RtsDynamicIsland.get().renderHud(mc, true);
    }

    /** Invoked by {@code MixinGuiScreen} on {@code GuiScreen.handleMouseInput} HEAD to route clicks to the Dynamic Island card. */
    public static boolean handleGuiScreenMouseClick(GuiScreen gui) {
        if (!RtsConfig.showHud || gui == null) return false;
        if (shouldSuppressIslandOnGui(gui)) return false;
        if (MuoniumIslandBridge.isMuoniumIslandActive()) return false;
        if (!Mouse.getEventButtonState()) return false; // trigger on button press only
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
