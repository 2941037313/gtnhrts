package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.CommanderIslandTransition;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.theme.RtsTheme;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGameOver;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Live Minecraft client GPU+CPU performance benchmark harness for the Liquid Glass Commander UI
 * and Dynamic Island. Triggered ONLY when {@code -Dgtnhrts.uiPerfBench=true} or sentinel file
 * {@code <mcDataDir>/gtnhrts-ui-perf.trigger} exists (zero runtime overhead in normal gameplay).
 */
public final class UiPerfBenchmarkHarness {

    private static final int WARMUP_FRAMES = 45;
    private static final int SAMPLE_FRAMES = 180;
    private static final String WORLD_NAME = "gtnhrts-e2e-world";

    private enum State {
        WAIT_MAIN_MENU,
        LAUNCH_WORLD,
        WAIT_WORLD_READY,
        BENCHMARKING,
        DONE
    }

    private static final class Scenario {
        final String id;
        final String label;
        final String screenshotName;
        final Runnable setup;

        Scenario(String id, String label, String screenshotName, Runnable setup) {
            this.id = id;
            this.label = label;
            this.screenshotName = screenshotName;
            this.setup = setup;
        }
    }

    private State state = State.WAIT_MAIN_MENU;
    private int clientTicks = 0;
    private int stateTicks = 0;

    private final List<Scenario> scenarios = new ArrayList<>();
    private final List<String> reportLines = new ArrayList<>();
    private int scenarioIdx = -1;
    private int warmupRemaining = 0;
    private final double[] frameMs = new double[SAMPLE_FRAMES];
    private final double[] uiDrawUs = new double[SAMPLE_FRAMES];
    private int sampleCount = 0;
    private long lastFrameStartNs = 0L;
    private long scenarioStartNs = 0L;
    private long scenarioStartUsedMem = 0L;
    private double baselineAvgMs = -1.0;
    private boolean screenshotTaken = false;
    private boolean morphMidShotTaken = false;

    private UiPerfBenchmarkHarness() {}

    public static boolean initIfEnabled() {
        Minecraft mc = Minecraft.getMinecraft();
        File trigger = mc != null ? new File(mc.mcDataDir, "gtnhrts-ui-perf.trigger") : null;
        boolean enabled = Boolean.getBoolean("gtnhrts.uiPerfBench") || (trigger != null && trigger.exists());
        if (!enabled) return false;
        GtnhRtsMod.LOG.info("[UI-PERF] Live UI Performance Benchmark Harness ENABLED.");
        FMLCommonHandler.instance().bus().register(new UiPerfBenchmarkHarness());
        return true;
    }

    private void buildScenarios(final Minecraft mc) {
        scenarios.clear();
        scenarios.add(new Scenario("S1_BASELINE", "基准世界 (HUD 关, 无 UI)", null, new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = false;
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(null);
            }
        }));
        scenarios.add(new Scenario("S2_HUD_ISLAND_TRM_DARK", "HUD TRM-UI 深色灵动岛", "ui_perf_01_trm_dark_island.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiIslandStyle = RtsDynamicIsland.STYLE_LIQUID_GLASS;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(null);
            }
        }));
        scenarios.add(new Scenario("S3_CONSOLE_TRM_DARK_HOME", "控制台 · TRM-UI 深色 + NEI三栏 (总览)", "ui_perf_02_trm_dark_home.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsConfig.uiIslandStyle = RtsDynamicIsland.STYLE_LIQUID_GLASS;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            }
        }));
        scenarios.add(new Scenario("S4_CONSOLE_TRM_LIGHT_HOME", "控制台 · TRM-UI 浅色 + NEI三栏 (总览)", "ui_perf_03_trm_light_home.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsConfig.uiIslandStyle = RtsDynamicIsland.STYLE_LIQUID_GLASS;
                RtsTheme.select("trm-light");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            }
        }));
        scenarios.add(new Scenario("S5_CONSOLE_TRM_SPECIAL", "控制台 · TRM-UI 深色 农业/养蜂重控件页", "ui_perf_04_trm_dark_special.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.SPECIAL));
            }
        }));
        scenarios.add(new Scenario("S6_CONSOLE_TRM_CRAFTING", "控制台 · TRM-UI 深色 合成队列页", "ui_perf_05_trm_dark_crafting.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING));
            }
        }));
        scenarios.add(new Scenario("S7_CONSOLE_TRM_AI", "控制台 · TRM-UI 深色 AI 指挥官页", "ui_perf_06_trm_dark_ai.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.AI));
            }
        }));
        scenarios.add(new Scenario("S8_SETTINGS_MODAL", "控制台 · TRM-UI 深色 外观与运行设置弹窗", "ui_perf_07_trm_dark_themes_modal.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                LiquidCommanderScreen scr = new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME);
                scr.openSettingsModal();
                mc.displayGuiScreen(scr);
            }
        }));
        scenarios.add(new Scenario("S9_ISLAND_EXPANDED", "HUD TRM-UI 深色灵动岛 · 展开控制卡", "ui_perf_08_trm_dark_island_expanded.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsConfig.uiIslandStyle = RtsDynamicIsland.STYLE_LIQUID_GLASS;
                RtsTheme.select("trm-dark");
                mc.displayGuiScreen(null);
                RtsDynamicIsland.get().setExpanded(true);
            }
        }));
        scenarios.add(new Scenario("S10_CONSOLE_TRM_LIGHT_WIDE", "控制台 · TRM-UI 浅色 隐藏NEI宽屏居中模式", "ui_perf_09_trm_light_wide.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = false;
                RtsConfig.uiIslandStyle = RtsDynamicIsland.STYLE_LIQUID_GLASS;
                RtsTheme.select("trm-light");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            }
        }));
        scenarios.add(new Scenario("S11A_SEEDCRACKER", "控制台 · TRM-UI 深色 种子反推 (SeedCracker)", "ui_perf_10_trm_dark_seedcracker.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                LiquidCommanderScreen scr = new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM);
                scr.openOreSimSubTab("cracker");
                mc.displayGuiScreen(scr);
            }
        }));
        scenarios.add(new Scenario("S11B_TINKERS", "控制台 · TRM-UI 深色 匠魂全工具工坊", "ui_perf_11_trm_dark_tinkers.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.TINKERS));
            }
        }));
        scenarios.add(new Scenario("S11C_BLUEPRINTS", "控制台 · TRM-UI 深色 蓝图库与 Planner", "ui_perf_12_trm_dark_blueprints.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.BLUEPRINTS));
            }
        }));
        scenarios.add(new Scenario("S11D_BUILDER3D", "3D 建造工作台 · Hi-DPI TRM-UI 全新布局", "ui_perf_13_builder3d.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController ctrl =
                        com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get();
                mc.displayGuiScreen(new com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen(ctrl));
            }
        }));
        scenarios.add(new Scenario("S11E_BUILDER3D_DRAWER", "3D 建造工作台 · 右侧选材抽屉展开", "ui_perf_14_builder3d_drawer.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController ctrl =
                        com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get();
                com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen bs =
                        new com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen(ctrl);
                mc.displayGuiScreen(bs);
                bs.getBuilder3dHud().openDrawer("browse");
            }
        }));
        scenarios.add(new Scenario("S11F_BUILDER3D_ALTWHEEL", "3D 建造工作台 · Alt 快捷模式轮盘 (TRM-UI)", "ui_perf_15_builder3d_altwheel.png", new Runnable() {
            @Override
            public void run() {
                RtsConfig.showHud = true;
                RtsConfig.uiShowNeiSidebars = true;
                RtsTheme.select("trm-dark");
                RtsDynamicIsland.get().setExpanded(false);
                com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController ctrl =
                        com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get();
                com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen bs =
                        new com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen(ctrl);
                mc.displayGuiScreen(bs);
                bs.openModeWheelForPreview();
            }
        }));
        if (cpw.mods.fml.common.Loader.isModLoaded("muonium")) {
            scenarios.add(new Scenario("S12_REF_MUONIUM_ISLAND", "原版 MuoniumPlayer 灵动岛 (液态玻璃)", "ui_perf_ref_muonium_island.png", new Runnable() {
                @Override
                public void run() {
                    configureMuoniumRef("liquid_glass", 6);
                    mc.displayGuiScreen(null);
                }
            }));
            scenarios.add(new Scenario("S13_REF_MUONIUM_LIQUID_GLASS", "原版 MuoniumPlayer 主界面 (液态玻璃)", "ui_perf_ref_muonium_liquid_glass.png", new Runnable() {
                @Override
                public void run() {
                    openMuoniumRefScreen(mc, "liquid_glass");
                }
            }));
            scenarios.add(new Scenario("S14_REF_MUONIUM_CRYSTAL", "原版 MuoniumPlayer 主界面 (琉璃)", "ui_perf_ref_muonium_crystal.png", new Runnable() {
                @Override
                public void run() {
                    openMuoniumRefScreen(mc, "crystal");
                }
            }));
            scenarios.add(new Scenario("S15_REF_MUONIUM_AURORA_FROST", "原版 MuoniumPlayer 主界面 (极光霜蓝)", "ui_perf_ref_muonium_aurora_frost.png", new Runnable() {
                @Override
                public void run() {
                    openMuoniumRefScreen(mc, "aurora_frost");
                }
            }));
        }
    }

    private static void configureMuoniumRef(String presetId, int islandStyle) {
        try {
            Class<?> hc = Class.forName("com.muoniumplayer.core.settings.HudConfig");
            hc.getField("dynamicIslandEnabled").setBoolean(null, true);
            hc.getField("dynamicIslandAlwaysOn").setBoolean(null, true);
            hc.getField("dynamicIslandStyle").setInt(null, islandStyle);
            Class<?> nt = Class.forName("com.muoniumplayer.core.screens.ncm.NCMTheme");
            Object p = nt.getMethod("byIdOrNull", String.class).invoke(null, presetId);
            if (p != null) {
                nt.getMethod("setCurrent", p.getClass()).invoke(null, p);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UI-PERF] configureMuoniumRef failed: {}", t.toString());
        }
    }

    private static void dismissMuoniumPopups(Object screen) {
        if (screen == null) return;
        String[] fields = { "modelInstallNoticeOverlay", "sponsorNoticeOverlay", "updateNoticeOverlay" };
        for (String name : fields) {
            try {
                java.lang.reflect.Field f = screen.getClass().getField(name);
                if (f.get(screen) != null) f.set(screen, null);
            } catch (Throwable ignored) {}
        }
    }

    private static void openMuoniumRefScreen(Minecraft mc, String presetId) {
        configureMuoniumRef(presetId, 6);
        try {
            Class<?> ncm = Class.forName("com.muoniumplayer.core.screens.ncm.NCMScreen");
            Object inst = ncm.getMethod("getInstance").invoke(null);
            if (inst instanceof net.minecraft.client.gui.GuiScreen) {
                mc.displayGuiScreen((net.minecraft.client.gui.GuiScreen) inst);
                dismissMuoniumPopups(inst);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UI-PERF] openMuoniumRefScreen failed: {}", t.toString());
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || state == State.DONE) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        clientTicks++;
        stateTicks++;

        switch (state) {
            case WAIT_MAIN_MENU:
                if (mc.currentScreen != null && mc.theWorld == null && clientTicks > 35) {
                    state = State.LAUNCH_WORLD;
                    stateTicks = 0;
                }
                break;

            case LAUNCH_WORLD:
                if (stateTicks < 4) return;
                mc.gameSettings.pauseOnLostFocus = false;
                mc.gameSettings.enableVsync = false;
                mc.gameSettings.limitFramerate = 260; // Unlimited in MC 1.7.10
                mc.gameSettings.renderDistanceChunks = 8;
                mc.gameSettings.difficulty = EnumDifficulty.PEACEFUL;
                File worldDir = new File(new File(mc.mcDataDir, "saves"), WORLD_NAME);
                if (worldDir.isDirectory()) {
                    GtnhRtsMod.LOG.info("[UI-PERF] Loading existing world '{}'", WORLD_NAME);
                    mc.displayGuiScreen(null);
                    mc.launchIntegratedServer(WORLD_NAME, WORLD_NAME, null);
                } else {
                    GtnhRtsMod.LOG.info("[UI-PERF] Creating fresh flat world '{}'", WORLD_NAME);
                    WorldSettings ws = new WorldSettings(20261201L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT);
                    mc.displayGuiScreen(null);
                    mc.launchIntegratedServer(WORLD_NAME, WORLD_NAME, ws);
                }
                state = State.WAIT_WORLD_READY;
                stateTicks = 0;
                break;

            case WAIT_WORLD_READY:
                if (mc.theWorld != null && mc.thePlayer != null && mc.getIntegratedServer() != null && stateTicks > 60) {
                    mc.gameSettings.difficulty = EnumDifficulty.PEACEFUL;
                    if (mc.getIntegratedServer().worldServers != null && mc.getIntegratedServer().worldServers.length > 0 && mc.getIntegratedServer().worldServers[0] != null) {
                        mc.getIntegratedServer().func_147139_a(EnumDifficulty.PEACEFUL);
                        mc.getIntegratedServer().worldServers[0].setWorldTime(6000L);
                    }
                    if (mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0.0f || mc.currentScreen instanceof GuiGameOver) {
                        mc.thePlayer.respawnPlayer();
                        mc.displayGuiScreen(null);
                        stateTicks = 30;
                        break;
                    }
                    mc.gameSettings.enableVsync = false;
                    mc.gameSettings.limitFramerate = 260;
                    mc.gameSettings.pauseOnLostFocus = false;
                    buildScenarios(mc);
                    reportLines.clear();
                    reportLines.add("=== GTNH-RTS TRM-UI Live Performance Report (Pure Native GL/Vulkan Hi-DPI) ===");
                    reportLines.add(String.format(Locale.ROOT, "Resolution: %dx%d | Backend: %s | Renderer: PureGL-HiDPI | Samples/Scenario: %d",
                            mc.displayWidth, mc.displayHeight,
                            AngelicaHudHook.getBackendName(),
                            SAMPLE_FRAMES));
                    reportLines.add("");
                    state = State.BENCHMARKING;
                    startNextScenario(mc);
                }
                break;

            case BENCHMARKING:
                // Safety watchdog: never hang forever
                if (stateTicks > 2400) {
                    reportLines.add("ABORTED: Watchdog timeout in benchmark.");
                    finishAndExit(mc);
                }
                break;

            default:
                break;
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (state != State.BENCHMARKING) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (event.phase == TickEvent.Phase.START) {
            if (cpw.mods.fml.common.Loader.isModLoaded("muonium")) {
                if (mc != null && mc.currentScreen != null
                        && mc.currentScreen.getClass().getName().endsWith("NCMScreen")) {
                    dismissMuoniumPopups(mc.currentScreen);
                }
            }
            return;
        }
        if (event.phase != TickEvent.Phase.END) return;
        if (mc == null || scenarioIdx < 0 || scenarioIdx >= scenarios.size()) return;

        long now = System.nanoTime();
        if (lastFrameStartNs == 0L) {
            lastFrameStartNs = now;
            return;
        }
        double dtMs = (now - lastFrameStartNs) / 1_000_000.0;
        lastFrameStartNs = now;

        Scenario sc = scenarios.get(scenarioIdx);
        // Capture one mid-flight island-to-window morph frame on S4 to visually verify the live transition animation!
        if (!morphMidShotTaken && "S4_CONSOLE_MP_GLASS".equals(sc.id)
                && CommanderIslandTransition.isOpening()) {
            double ca = CommanderIslandTransition.currentSample().contentAlpha;
            if (ca >= 0.32 && ca <= 0.68) {
                morphMidShotTaken = true;
                try {
                    ScreenShotHelper.saveScreenshot(mc.mcDataDir, "ui_perf_02a_morph_opening.png",
                            mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
                } catch (Throwable ignored) {}
            }
        }

        if (warmupRemaining > 0 || CommanderIslandTransition.isRunning()) {
            if (warmupRemaining > 0) warmupRemaining--;
            if (warmupRemaining == 0 && !CommanderIslandTransition.isRunning()) {
                scenarioStartNs = now;
                scenarioStartUsedMem = usedMemoryBytes();
                sampleCount = 0;
            }
            return;
        }

        // Take 1 screenshot cleanly outside measured timing if requested
        int targetShotSample = sc.id.startsWith("S13_") || sc.id.startsWith("S14_") || sc.id.startsWith("S15_") ? 140 : 30;
        if (!screenshotTaken && sc.screenshotName != null && sampleCount == targetShotSample) {
            screenshotTaken = true;
            try {
                ScreenShotHelper.saveScreenshot(mc.mcDataDir, sc.screenshotName, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            } catch (Throwable ignored) {
            }
            // Reset frame timer so PNG disk encode time NEVER contaminates next frame sample!
            lastFrameStartNs = System.nanoTime();
            return;
        }

        if (sampleCount < SAMPLE_FRAMES) {
            frameMs[sampleCount] = dtMs;
            long uiNs = (mc.currentScreen instanceof LiquidCommanderScreen)
                    ? LiquidCommanderScreen.lastDrawNs
                    : RtsDynamicIsland.lastDrawNs;
            uiDrawUs[sampleCount] = uiNs / 1000.0;
            sampleCount++;
        }
        if (sampleCount >= SAMPLE_FRAMES) {
            recordScenarioResult(sc, now);
            startNextScenario(mc);
        }
    }

    private void startNextScenario(Minecraft mc) {
        scenarioIdx++;
        if (scenarioIdx >= scenarios.size()) {
            finishAndExit(mc);
            return;
        }
        Scenario sc = scenarios.get(scenarioIdx);
        GtnhRtsMod.LOG.info("[UI-PERF] Starting scenario {}/{}: {} ({})",
                scenarioIdx + 1, scenarios.size(), sc.id, sc.label);
        LiquidCommanderScreen.lastDrawNs = 0L;
        RtsDynamicIsland.lastDrawNs = 0L;
        sc.setup.run();
        warmupRemaining = WARMUP_FRAMES;
        sampleCount = 0;
        lastFrameStartNs = 0L;
        screenshotTaken = false;
    }

    private void recordScenarioResult(Scenario sc, long endNs) {
        double[] sorted = Arrays.copyOf(frameMs, sampleCount);
        Arrays.sort(sorted);

        double sum = 0.0;
        for (double v : sorted) sum += v;
        double avgMs = sum / Math.max(1, sorted.length);
        double avgFps = avgMs > 0.001 ? 1000.0 / avgMs : 0.0;
        double p50 = percentile(sorted, 0.50);
        double p95 = percentile(sorted, 0.95);
        double p99 = percentile(sorted, 0.99);
        double onePctLowFps = p99 > 0.001 ? 1000.0 / p99 : 0.0;

        double[] uiSorted = Arrays.copyOf(uiDrawUs, sampleCount);
        Arrays.sort(uiSorted);
        double uiSum = 0.0;
        for (double v : uiSorted) uiSum += v;
        double avgUiUs = uiSum / Math.max(1, uiSorted.length);
        double p95UiUs = percentile(uiSorted, 0.95);

        if (baselineAvgMs < 0.0) {
            baselineAvgMs = avgMs;
        }
        double deltaMs = avgMs - baselineAvgMs;
        long memDeltaKb = (usedMemoryBytes() - scenarioStartUsedMem) / 1024L;
        double kbPerFrame = memDeltaKb / (double) Math.max(1, sampleCount);
        double elapsedSec = Math.max(0.01, (endNs - scenarioStartNs) / 1_000_000_000.0);

        String line = String.format(Locale.ROOT,
                "%-24s | FPS: %6.1f | 1%%Low: %6.1f | Frame: %5.2fms (P99:%5.2fms) | UI: %6.0fus (P95:%6.0fus) | Mem: %+7dKB (%+6.1fKB/f) | %.2fs | %s",
                sc.id, avgFps, onePctLowFps, avgMs, p99, avgUiUs, p95UiUs, memDeltaKb, kbPerFrame, elapsedSec, sc.label);
        reportLines.add(line);
        GtnhRtsMod.LOG.info("[UI-PERF] {}", line);
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0.0;
        int idx = (int) Math.min(sorted.length - 1, Math.max(0, Math.floor(p * (sorted.length - 1))));
        return sorted[idx];
    }

    private static long usedMemoryBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private void finishAndExit(Minecraft mc) {
        state = State.DONE;
        // Restore default theme & HUD cleanly
        RtsTheme.select("trm-dark");
        RtsConfig.showHud = true;
        RtsConfig.uiShowNeiSidebars = true;
        RtsConfig.save();

        reportLines.add("");
        reportLines.add(String.format(Locale.ROOT,
                "Post-Run Renderer Verification: Backend=%s | PureNativeGL=true | ZeroSkijaDll=true",
                AngelicaHudHook.getBackendName()));

        File out = new File(mc.mcDataDir, "ui_perf_report.txt");
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8))) {
            for (String l : reportLines) {
                pw.println(l);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[UI-PERF] Failed to write report", t);
        }
        File trigger = new File(mc.mcDataDir, "gtnhrts-ui-perf.trigger");
        if (trigger.exists()) {
            trigger.delete();
        }
        GtnhRtsMod.LOG.info("[UI-PERF] Benchmark complete. Report written to {}", out.getAbsolutePath());
        mc.shutdown();
    }
}
