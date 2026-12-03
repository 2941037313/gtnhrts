package com.gtnhrts;

import com.gtnhrts.compat.muonium.GtnhRtsLateMixinLoader;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the GTNH-RTS Liquid Glass Theme engine, 10-slot HSB custom palette,
 * optional MuoniumPlayer v2.7.1-gtnh.3 Late Mixin gating, and Dual-Mode Seamless Dynamic Island.
 */
public class LiquidGlassUiTest {

    @Test
    public void officialThemeCatalogAndGlassLookMath() {
        assertEquals(2, RtsTheme.all().size(), "Must expose only TRM-UI Dark and TRM-UI Light themes");
        assertEquals("trm-dark", RtsTheme.byId("trm-dark").id);
        assertEquals("trm-light", RtsTheme.byId("trm-light").id);
        assertEquals("trm-dark", RtsTheme.byId("unknown-legacy-id").id, "Legacy theme IDs must fall back to TRM Dark");
        assertEquals(RtsTheme.GlassEngineMode.TRM, RtsTheme.byId("trm-dark").engine);
        assertEquals(RtsTheme.GlassEngineMode.TRM, RtsTheme.byId("trm-light").engine);
        assertFalse(RtsTheme.byId("trm-dark").trueGlass);
        assertFalse(RtsTheme.byId("trm-light").trueGlass);
        assertTrue(RtsTheme.byId("trm-dark").base.dark);
        assertFalse(RtsTheme.byId("trm-light").base.dark);
        assertEquals("trm-dark", RtsConfig.uiThemeId, "Default UI theme should be Vulkan-safe TRM-UI Dark");

        // TRM-UI semantic tokens stay distinct across Light & Dark palettes
        RtsTheme.Palette darkPal = RtsTheme.byId("trm-dark").base;
        RtsTheme.Palette lightPal = RtsTheme.byId("trm-light").base;
        assertNotEquals(darkPal.trmShellBg(), darkPal.trmWorkspaceBg());
        assertNotEquals(lightPal.trmShellBg(), lightPal.trmWorkspaceBg());
        assertEquals(0xFFFFFFFF, lightPal.trmSurface());
        assertNotEquals(darkPal.trmOk(), lightPal.trmOk());

        // Theme cycling wraps cleanly between TRM Dark & TRM Light
        String prevTheme = RtsConfig.uiThemeId;
        try {
            RtsConfig.uiThemeId = "trm-dark";
            RtsTheme.ThemeDef first = RtsTheme.active();
            for (int i = 0; i < RtsTheme.all().size(); i++) {
                RtsTheme.cycle(1);
            }
            assertEquals(first.id, RtsTheme.active().id);
        } finally {
            RtsConfig.uiThemeId = prevTheme;
        }

        // All 15 GTNH voltage tiers ULV..MAX
        assertEquals(15, RtsTheme.GT_TIER_NAMES.length);
        assertEquals("ULV", RtsTheme.GT_TIER_NAMES[0]);
        assertEquals("MAX", RtsTheme.GT_TIER_NAMES[14]);
        assertEquals(4, RtsTheme.tierIndexFromName("EV Assembler"));

        // Pure native GL/Vulkan renderer helpers work cleanly with zero Skija dependency
        assertFalse(LiquidGlassRenderer.isShaderPathActive());
        LiquidGlassRenderer.resetFrameState();
        LiquidGlassRenderer.pushAlpha(0.5f);
        assertEquals(0x80FFFFFF, LiquidGlassRenderer.modulateAlpha(0xFFFFFFFF));
        LiquidGlassRenderer.pushAlpha(0.5f);
        assertEquals(0x40FFFFFF, LiquidGlassRenderer.modulateAlpha(0xFFFFFFFF));
        LiquidGlassRenderer.popAlpha();
        LiquidGlassRenderer.popAlpha();
        assertEquals(0xFFFFFFFF, LiquidGlassRenderer.modulateAlpha(0xFFFFFFFF));

        // 2x Hi-DPI Java2D font measurement & trimming work cleanly in headless JVM
        RtsTrueTypeFont font = RtsTrueTypeFont.regular(13.0f);
        assertTrue(font.height() > 10.0f);
        assertTrue(font.width("TRM-UI 工业指挥台") > 20.0f);
        assertTrue(font.trim("这是一个很长的测试字符串用于验证裁剪", 40.0f).endsWith("…"));
    }

    @Test
    public void customPaletteOverridesAndSerialization() {
        String tid = "trm-dark";
        RtsTheme.resetCustomSlots(tid);
        int origAccent = RtsTheme.byId(tid).base.accent;

        RtsTheme.setCustomSlot(tid, "accent", 0xFF38BDF8);
        RtsTheme.setCustomSlot(tid, "bg", 0xFF101824);
        RtsTheme.Palette resolved = RtsTheme.resolvedPalette(RtsTheme.byId(tid));
        assertEquals(0xFF38BDF8, resolved.accent);
        assertEquals(0xFF101824, resolved.bg);

        String savedJson = RtsConfig.uiCustomPaletteJson;
        assertNotNull(savedJson);
        assertTrue(savedJson.contains("accent"));
        assertTrue(savedJson.contains("bg"));

        // Restore defaults cleanly
        RtsTheme.resetCustomSlots(tid);
        assertEquals(origAccent, RtsTheme.resolvedPalette(RtsTheme.byId(tid)).accent);
    }

    @Test
    public void lateMixinLoaderOnlyActivatesWhenMuoniumInstalled() {
        GtnhRtsLateMixinLoader loader = new GtnhRtsLateMixinLoader();
        assertEquals("mixins.gtnhrts_late.json", loader.getMixinConfig());

        // Without MuoniumPlayer -> zero mixins loaded, zero crash risk
        Set<String> withoutMuonium = new HashSet<>(Arrays.asList("gregtech", "NotEnoughItems", "angelica"));
        List<String> none = loader.getMixins(withoutMuonium);
        assertTrue(none.isEmpty());
        assertTrue(loader.getMixins(Collections.emptySet()).isEmpty());
        assertTrue(loader.getMixins(null).isEmpty());

        // With MuoniumPlayer (modid = "muonium") -> loads optional ambient capture hook
        Set<String> withMuonium = new HashSet<>(Arrays.asList("gregtech", "muonium", "angelica"));
        List<String> mixins = loader.getMixins(withMuonium);
        assertEquals(1, mixins.size());
        assertEquals("MixinMuoniumIslandAmbientStatus", mixins.get(0));
    }

    @Test
    public void dualModeDynamicIslandTwoWayAndThreeWayRotation() {
        boolean prevRotate = RtsConfig.uiIslandRotate;
        try {
            RtsConfig.uiIslandRotate = true;
            MuoniumIslandBridge.setLockedPage(null);

            // 2-way rotation (no music): 4.5s STATUS + 5.0s RTS_QUEUE = 9.5s cycle
            assertEquals(MuoniumIslandBridge.RotationPage.STATUS,
                    MuoniumIslandBridge.currentActivePage(1000L, false));
            assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                    MuoniumIslandBridge.currentActivePage(6000L, false));

            // 3-way rotation (MuoniumPlayer music playing): 4.5s STATUS -> 5.5s NOW_PLAYING -> 5.0s RTS_QUEUE
            assertEquals(MuoniumIslandBridge.RotationPage.STATUS,
                    MuoniumIslandBridge.currentActivePage(1000L, true));
            assertEquals(MuoniumIslandBridge.RotationPage.NOW_PLAYING,
                    MuoniumIslandBridge.currentActivePage(6000L, true));
            assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                    MuoniumIslandBridge.currentActivePage(11500L, true));

            // Page lock respected (and falls back from NOW_PLAYING -> RTS_QUEUE when no music)
            MuoniumIslandBridge.setLockedPage(MuoniumIslandBridge.RotationPage.NOW_PLAYING);
            assertEquals(MuoniumIslandBridge.RotationPage.NOW_PLAYING,
                    MuoniumIslandBridge.currentActivePage(100L, true));
            assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                    MuoniumIslandBridge.currentActivePage(100L, false));

            // Standalone mode safe when MuoniumPlayer is not on test classpath
            MuoniumIslandBridge.setLockedPage(null);
            assertFalse(MuoniumIslandBridge.isMuoniumIslandActive());
            assertEquals("", MuoniumIslandBridge.getCurrentMusicTitle());
            assertDoesNotThrow(() -> MuoniumIslandBridge.publishNotice("测试通知", "无 MuoniumPlayer 安全运行", "ok"));
            assertEquals("液态玻璃", MuoniumIslandBridge.styleName(6));
            assertEquals("音乐胶囊", MuoniumIslandBridge.styleName(8));
            assertEquals("经典胶囊", MuoniumIslandBridge.styleName(0));
            assertEquals("紧凑状态", MuoniumIslandBridge.styleName(2));
            assertEquals("回弹胶囊", MuoniumIslandBridge.styleName(7));
        } finally {
            RtsConfig.uiIslandRotate = prevRotate;
            MuoniumIslandBridge.setLockedPage(null);
        }
    }

    @Test
    public void modalIsolationAndWidgetRegressionChecks() {
        com.gtnhrts.ui.screen.LiquidWidgets ui = new com.gtnhrts.ui.screen.LiquidWidgets();
        ui.beginFrame();

        // Underlying page input & hit registered BEFORE modal opens
        com.gtnhrts.ui.screen.LiquidWidgets.TextInput bgInput = ui.registerInput("bg_in", "hello", "ph", 32);
        bgInput.lastX = 100; bgInput.lastY = 100; bgInput.lastW = 200; bgInput.lastH = 30;
        bgInput.visibleThisFrame = true;
        final int[] bgClicks = { 0 };
        final int[] modalClicks = { 0 };
        ui.addHit(100, 100, 200, 30, () -> bgClicks[0]++);

        // Open modal layer -> blocks underlying input & hits at identical coordinates!
        ui.beginModalLayer();
        ui.addHit(100, 100, 200, 30, () -> modalClicks[0]++);

        assertTrue(ui.handleMouseClicked(150, 115, 0));
        assertEquals(0, bgClicks[0], "Modal layer must prevent click-through into background hits");
        assertEquals(1, modalClicks[0], "Modal layer hit must receive click");
        assertNull(ui.getFocusedInputId(), "Background TextInput must not steal focus through open modal");

        // Next frame without modal -> TextInput accepts Ctrl+A (non-destructive select-all) and Backspace
        ui.beginFrame();
        bgInput.lastX = 100; bgInput.lastY = 100; bgInput.lastW = 200; bgInput.lastH = 30;
        bgInput.visibleThisFrame = true;
        assertTrue(ui.handleMouseClicked(150, 115, 0));
        assertEquals("bg_in", ui.getFocusedInputId());
        assertTrue(ui.handleKeyTyped((char) 1, 0), "Ctrl+A char 1 selects all without erasing text");
        assertEquals("hello", bgInput.value);
        assertTrue(bgInput.allSelected);
        assertTrue(ui.handleKeyTyped('x', 0), "Typing after Ctrl+A replaces selected text");
        assertEquals("x", bgInput.value);
        assertFalse(bgInput.allSelected);

        // Bee mutation percentage normalizer handles both 0..1 and 0..100 inputs (never 1500%!)
        assertEquals(15, com.gtnhrts.bees.BeeBreedingPlanner.normalizeChancePercent(15.0f));
        assertEquals(15, com.gtnhrts.bees.BeeBreedingPlanner.normalizeChancePercent(0.15f));
        assertEquals(100, com.gtnhrts.bees.BeeBreedingPlanner.normalizeChancePercent(100.0f));
        assertEquals(0, com.gtnhrts.bees.BeeBreedingPlanner.normalizeChancePercent(0.0f));

        // CJK + newline text wrapping produces bounded lines
        RtsTrueTypeFont font = RtsTrueTypeFont.regular(12.5f);
        List<String> wrapped = font.wrap("第一行测试内容非常长需要自动换行到下一行\n第二段内容继续换行验证", 90.0f, 6);
        assertTrue(wrapped.size() >= 3 && wrapped.size() <= 6, "Expected multi-line wrap, got " + wrapped);
    }

    @Test
    void pass2DeepFunctionalRegressionChecks() {
        // 1. Dynamic Island GUI suppression avoids null & avoids top-bar conflicts (pure headless policy)
        assertTrue(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(true, false, false, false, true));

        // 2. Per-item recipe unpin removes only the requested canonical key
        com.gtnhrts.recipe.ProductionQueue pq = com.gtnhrts.recipe.ProductionQueue.get();
        pq.clearPinnedRecipes();
        com.gtnhrts.recipe.ItemKey kA = new com.gtnhrts.recipe.ItemKey("minecraft:iron_ingot", 0);
        com.gtnhrts.recipe.ItemKey kB = new com.gtnhrts.recipe.ItemKey("minecraft:gold_ingot", 0);
        pq.pinRecipe(kA, "vanilla:furnace");
        pq.pinRecipe(kB, "gt.recipe.alloy");
        assertEquals(2, pq.getPinnedRecipes().size());
        assertTrue(pq.unpinRecipe(kA.canonicalKey()));
        assertFalse(pq.unpinRecipe(kA.canonicalKey()));
        assertEquals(1, pq.getPinnedRecipes().size());
        assertTrue(pq.getPinnedRecipes().containsKey(kB.canonicalKey()));
        pq.clearPinnedRecipes();

        // 3. RecipeTreeNode stock leaves produce non-empty notes cleanly under headless JVM
        com.gtnhrts.recipe.RecipeTreeNode toolLeaf = com.gtnhrts.recipe.RecipeTreeNode.fromStock(kA, 1, true);
        com.gtnhrts.recipe.RecipeTreeNode stockLeaf = com.gtnhrts.recipe.RecipeTreeNode.fromStock(kB, 4, false);
        assertFalse(toolLeaf.statusNote.isEmpty());
        assertFalse(stockLeaf.statusNote.isEmpty());
    }

    @Test
    void pass3UiLayoutAndLightModeRegressionChecks() {
        // 1. Dynamic Island width clamps safely on narrow screens and keeps expanded transport controls symmetric
        assertEquals(348.0, com.gtnhrts.ui.island.RtsDynamicIsland.Layout.clampIslandWidth(348.0, 1280.0), 0.01);
        assertEquals(296.0, com.gtnhrts.ui.island.RtsDynamicIsland.Layout.clampIslandWidth(520.0, 320.0), 0.01);
        assertEquals(150.0, com.gtnhrts.ui.island.RtsDynamicIsland.Layout.clampIslandWidth(120.0, 180.0), 0.01);
        double prevCtrlX = -1.0;
        for (int i = 0; i < 5; i++) {
            double cx = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.expandedCtrlX(100.0, 348.0, i);
            assertTrue(cx > prevCtrlX + 50.0, "Expanded island controls must stay spaced without overlap");
            prevCtrlX = cx;
        }
        assertEquals(100.0 + 174.0, com.gtnhrts.ui.island.RtsDynamicIsland.Layout.expandedCtrlX(100.0, 348.0, 2), 0.01);

        // 2. Bottom-right TRM task HUD card clamps cleanly on wide, standard, narrow, and short viewports
        int[] wide = com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.computeCardBounds(1920, 1080, 10, 280.0);
        assertTrue(wide[0] >= 12 && wide[0] + wide[2] <= 1920 - 12);
        assertTrue(wide[1] >= 56 && wide[1] + wide[3] <= 1080 - 54);
        assertEquals(10, wide[4]);

        int[] narrow = com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.computeCardBounds(260, 240, 12, 320.0);
        assertTrue(narrow[0] >= 12 && narrow[0] + narrow[2] <= 260, "Narrow viewport HUD card must stay in-bounds");
        assertTrue(narrow[1] >= 12 && narrow[1] + narrow[3] <= 240, "Short viewport HUD card must stay in-bounds");
        assertTrue(narrow[4] >= 2 && narrow[4] < 12, "Short viewport must cap visible body lines cleanly");

        // 3. Settings modal (LiquidOverlays) clamps wheel scroll to [0, maxScrollPx] and resets on reopen
        com.gtnhrts.ui.screen.LiquidOverlays overlays = new com.gtnhrts.ui.screen.LiquidOverlays();
        overlays.open(com.gtnhrts.ui.screen.LiquidOverlays.Sheet.SETTINGS);
        assertTrue(overlays.isOpen());
        overlays.setMaxScrollForTest(100);
        overlays.scroll(-120);
        assertEquals(36, overlays.getScrollPx());
        overlays.scroll(-120);
        overlays.scroll(-120);
        overlays.scroll(-120);
        assertEquals(100, overlays.getScrollPx(), "Modal scroll must clamp at maxScrollPx");
        overlays.scroll(120);
        assertEquals(64, overlays.getScrollPx());
        overlays.open(com.gtnhrts.ui.screen.LiquidOverlays.Sheet.SETTINGS);
        assertEquals(0, overlays.getScrollPx(), "Reopening modal must reset scroll to top");

        // 4. TRM Light & Dark semantic tokens maintain strong foreground/surface distinction
        RtsTheme.Palette light = RtsTheme.byId("trm-light").base;
        RtsTheme.Palette dark = RtsTheme.byId("trm-dark").base;
        assertNotEquals(light.trmSurface(), light.ink);
        assertNotEquals(light.trmSurface(), light.trmWarn());
        assertNotEquals(light.trmSurface(), light.trmDanger());
        assertEquals(0xFFFFFFFF, light.onAccent());
        assertNotEquals(dark.trmSurface(), dark.ink);
        assertNotEquals(light.trmLine(), light.trmSurface());

        // 5. Enum localization helpers never leak raw uppercase English enum identifiers (pure nested Labels, zero GuiContainer)
        assertEquals("黑名单", com.gtnhrts.ui.screen.LiquidCommanderScreen.Labels.formatStorageFilterMode(
                com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.BLACKLIST));
        assertEquals("白名单", com.gtnhrts.ui.screen.LiquidCommanderScreen.Labels.formatStorageFilterMode(
                com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.WHITELIST));
        assertEquals("混合模式", com.gtnhrts.ui.screen.LiquidCommanderScreen.Labels.formatStorageFilterMode(
                com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.HYBRID));
        assertEquals("格雷单机", com.gtnhrts.ui.screen.LiquidCommanderScreen.Labels.formatStationType(
                com.gtnhrts.world.StationType.GT_SINGLEBLOCK));
        assertEquals("存储容器", com.gtnhrts.ui.screen.LiquidCommanderScreen.Labels.formatStationType(
                com.gtnhrts.world.StationType.STORAGE));

        // 6. Strict whitelist Dynamic Island suppression blocks third-party fullscreen Mod GUIs (e.g. GTNH Planner)
        assertTrue(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(false, false, false, false, true),
                "Arbitrary third-party GuiScreen must suppress Dynamic Island");
        assertTrue(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(false, false, false, true, true),
                "Vanilla Inventory with NEI visible must suppress Dynamic Island");
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(false, false, false, true, false),
                "Vanilla Inventory with NEI hidden allows Dynamic Island");
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(false, true, false, false, true),
                "Vanilla Chat must allow interactive Dynamic Island");
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.shouldSuppressForGui(false, false, true, false, true),
                "Vanilla Pause menu must allow interactive Dynamic Island");

        // 7. Dynamic Island idle pill width fits full hotkey subtitle with zero ellipsis truncation across all 5 styles
        int[] allStyles = { 6, 0, 2, 7, 8 };
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        String idleTitle = "GTNH-RTS 就绪";
        String idleSub = "[G] 3D · [F1] 控制台";
        for (int s : allStyles) {
            double pw = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.computeRtsPillWidth(s, idleTitle, idleSub);
            double leftOff = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextLeftOffset(s);
            double rightPad = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextRightMargin(s);
            double availForSub = pw - leftOff - fBold.width(idleTitle) - 8.0 - rightPad - fReg.width("· ");
            assertEquals(idleSub, fReg.trim(idleSub, (float) availForSub),
                    "Idle subtitle must not truncate for island style " + s);
        }

        // 8. 3D Builder material drawer filters out AE2FC fluid drops / non-placeable items while keeping GT machines & blocks
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("ae2fc:fluid_drop", 0)));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("ae2fc:fluid_packet", 0)));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("gregtech:gt.metaitem.01", 11032)));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("gregtech:gt.integrated_circuit", 1)));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("appliedenergistics2:item.ItemEncodedPattern", 0)));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("gregtech:gt.blockmachines", 1000)));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("gregtech:gt.blockcasings", 1)));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("appliedenergistics2:item.ItemMultiPart", 16)));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("StorageDrawers:fullDrawers1", 0)));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.MaterialFilter.isPlaceableKeyOnly(
                new com.gtnhrts.recipe.ItemKey("minecraft:stone", 0)));

        // 9. Builder3DHud Tool.REGION / Tool.WRENCH primary action buttons fit full Chinese labels with zero truncation
        assertEquals("准星箱子加名单", fBold.trim("准星箱子加名单", (float) (156.0 - 11.7 - 20.0)));
        assertEquals("连接准星方块", fBold.trim("连接准星方块", (float) (140.0 - 11.7 - 20.0)));
    }

    @Test
    void pass4UiPerfPrewarmDirtyRectAndBoxConfirmChecks() {
        // 1. Builder3DHud Tool.BOX awaiting-confirm button fits full label with zero truncation at both standard and compact widths
        RtsTrueTypeFont fBtn = RtsTrueTypeFont.bold(12.5f);
        int[] stdDims = com.gtnhrts.ui.screen.Builder3DHud.BoxConfirmLayout.computeWidths(680);
        String stdLbl = com.gtnhrts.ui.screen.Builder3DHud.BoxConfirmLayout.confirmLabel(stdDims[0]);
        assertEquals("确认放置 (Enter)", stdLbl);
        float stdMaxText = (float) Math.max(12.0, stdDims[2] - 11.7 - 20.0);
        assertEquals(stdLbl, fBtn.trim(stdLbl, stdMaxText),
                "Standard BOX confirm button must display full '确认放置 (Enter)' without ellipsis");

        int[] cmpDims = com.gtnhrts.ui.screen.Builder3DHud.BoxConfirmLayout.computeWidths(410);
        String cmpLbl = com.gtnhrts.ui.screen.Builder3DHud.BoxConfirmLayout.confirmLabel(cmpDims[0]);
        assertEquals("确认放置", cmpLbl);
        float cmpMaxText = (float) Math.max(12.0, cmpDims[2] - 11.7 - 20.0);
        assertEquals(cmpLbl, fBtn.trim(cmpLbl, cmpMaxText),
                "Compact BOX confirm button must display full '确认放置' without ellipsis");

        // 2. Incremental dirty-rect tracking in RtsTrueTypeFont tracks tight glyph sub-bounds (NOT full 1024x1024!)
        RtsTrueTypeFont testFont = RtsTrueTypeFont.regular(15.5f);
        int added = testFont.prewarmChars("增量脏矩形测试ABC");
        assertTrue(added >= 8, "Expected newly rasterized glyphs, got " + added);
        assertEquals(0, testFont.prewarmChars("增量脏矩形测试ABC"), "Second prewarm pass must hit cache with 0 new glyphs");
        int[] dirty = RtsTrueTypeFont.getPage0DirtyRectForTest(testFont);
        assertTrue(dirty[2] > 0 && dirty[2] < 600, "Dirty rect width must stay tight around new glyphs, got " + dirty[2]);
        assertTrue(dirty[3] > 0 && dirty[3] < 120, "Dirty rect height must stay tight around 1-2 rows, got " + dirty[3]);
        assertTrue(RtsTrueTypeFont.hasPendingGpuUploads(), "Pre-warmed CPU glyphs must be flagged for render-thread upload");

        // 3. Pure-CPU UiPrewarmer collects ASCII + zh_CN.lang + core UI charset and pre-rasterizes fonts/icons/patches with ZERO GL calls
        String charset = com.gtnhrts.ui.glass.UiPrewarmer.collectPrewarmCharSet();
        for (char c : "基地总览确认放置匠魂矿脉蓝图".toCharArray()) {
            assertTrue(charset.indexOf(c) >= 0, "Prewarm charset must include UI char '" + c + "'");
        }
        assertTrue(charset.length() >= 300, "Expected rich prewarm charset, got len=" + charset.length());

        int[] stats = com.gtnhrts.ui.glass.UiPrewarmer.runCpuPrewarmForTest();
        assertTrue(stats[0] >= 18, "Expected >=18 pre-warmed hot font buckets, got " + stats[0]);
        assertEquals(com.gtnhrts.ui.glass.RtsIcons.Icon.values().length, stats[2],
                "All 31 vector icons must pre-rasterize on CPU without OpenGL");
        assertTrue(stats[3] >= 40, "Expected >=40 pre-rasterized 9-slice fill/stroke/shadow patches, got " + stats[3]);
        assertTrue(com.gtnhrts.ui.glass.UiPrewarmer.isCpuPrewarmComplete());

        // 4. UiPerfTracker emits strictly once per target (zero per-frame log spam)
        com.gtnhrts.ui.glass.UiPerfTracker.resetForTest();
        assertFalse(com.gtnhrts.ui.glass.UiPerfTracker.hasLogged("Route:HOME"));
        assertTrue(com.gtnhrts.ui.glass.UiPerfTracker.recordFirstOpen("Route:HOME", 1_200_000L, 850_000L));
        assertTrue(com.gtnhrts.ui.glass.UiPerfTracker.hasLogged("Route:HOME"));
        assertFalse(com.gtnhrts.ui.glass.UiPerfTracker.recordFirstOpen("Route:HOME", 500_000L, 500_000L),
                "Second call for same target must be a no-op");
        com.gtnhrts.ui.glass.UiPerfTracker.resetForTest();
    }

    @Test
    void pass5DynamicIslandStableWidthAndZeroTruncationChecks() {
        // Pure headless regression via RtsDynamicIsland.Layout (zero net.minecraft.* / org.lwjgl.* loading)
        int[] allStyles = { 6, 0, 2, 7, 8 }; // Liquid Glass, Pill, Compact, Bounce, Music Capsule
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(com.gtnhrts.ui.island.RtsDynamicIsland.Layout.FONT_BOLD_SIZE);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(com.gtnhrts.ui.island.RtsDynamicIsland.Layout.FONT_SUB_SIZE);
        RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(com.gtnhrts.ui.island.RtsDynamicIsland.Layout.FONT_UNIT_SIZE);

        String idleTitle = "GTNH-RTS 就绪";
        String idleSub = "[G] 3D · [F1] 控制台";

        // 1. Fixed numeric slots strictly cover all 1..3-digit FPS/Ping values and every HH:mm clock string
        double fpsSlotW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.statusFpsValueSlotWidth();
        double pingSlotW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.statusPingValueSlotWidth();
        double clockSlotW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.statusClockSlotWidth();
        int[] sampleFps = { 0, 9, 59, 60, 120, 144, 240, 999 };
        int[] samplePings = { -1, 0, 5, 24, 88, 180, 999 };
        String[] sampleClocks = { "00:00", "09:05", "11:11", "18:52", "23:59" };

        for (int fps : sampleFps) {
            assertTrue(fBold.width(String.valueOf(fps)) <= fpsSlotW + 0.01,
                    "FPS slot must fit " + fps + " without jitter");
        }
        for (int ping : samplePings) {
            String pStr = ping >= 0 ? String.valueOf(ping) : "--";
            assertTrue(fBold.width(pStr) <= pingSlotW + 0.01,
                    "Ping slot must fit " + pStr + " without jitter");
        }
        for (String clk : sampleClocks) {
            assertTrue(fBold.width(clk) <= clockSlotW + 0.01,
                    "Clock slot must fit " + clk + " without jitter");
        }

        // 2. Digit stabilizer preserves hotkeys/identifiers (3D, F1, AE2, x64, [1]) and normalizes live counters
        assertEquals("[G] 3D · [F1] 控制台",
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("[G] 3D · [F1] 控制台", '8'));
        assertEquals("自建开 · AE2直拉",
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("自建开 · AE2直拉", '8'));
        assertEquals("[RTS] 电子电路 x64",
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("[RTS] 电子电路 x64", '8'));
        assertEquals("按 [1] 打开控制台启动",
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("按 [1] 打开控制台启动", '8'));
        assertEquals(
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("0% 0/12 · 并行1台", '8'),
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("100% 12/12 · 并行4台", '8'));
        assertEquals(
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("[RTS] 投影 5 · 拆除 0", '8'),
                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.stabilizeTaskDigitsForWidth("[RTS] 投影 120 · 拆除 15", '8'));

        // 3. Across ALL 5 styles: regular carousel pages (idle page <-> STATUS monitor page, varied timestamps,
        //    varied FPS/Ping/Clock values) produce strictly IDENTICAL target pill width (delta == 0) with zero truncation!
        boolean prevRotate = RtsConfig.uiIslandRotate;
        try {
            RtsConfig.uiIslandRotate = true;
            MuoniumIslandBridge.setLockedPage(null);

            long[] sampleTimestamps = { 0L, 1000L, 4499L, 4500L, 6000L, 9499L, 12000L, 18500L };
            for (int style : allStyles) {
                double expectedIdleCarouselW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        idleTitle, idleSub, idleTitle, idleSub,
                        false, false, "", "");

                boolean sawStatusPage = false;
                boolean sawRtsPage = false;
                for (int ti = 0; ti < sampleTimestamps.length; ti++) {
                    MuoniumIslandBridge.RotationPage page =
                            MuoniumIslandBridge.currentActivePage(sampleTimestamps[ti], false);
                    if (page == MuoniumIslandBridge.RotationPage.STATUS) sawStatusPage = true;
                    if (page == MuoniumIslandBridge.RotationPage.RTS_QUEUE) sawRtsPage = true;

                    // Target width across page switches, right-click page locks, and telemetry ticks must have delta == 0
                    double wAuto = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                            style, true, false, false, true, true, true,
                            idleTitle, idleSub, idleTitle, idleSub,
                            false, false, "", "");
                    double wLockStatus = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                            style, true, true, false, true, true, true,
                            idleTitle, idleSub, idleTitle, idleSub,
                            false, false, "", "");
                    double wLockRts = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                            style, true, false, true, true, true, true,
                            idleTitle, idleSub, idleTitle, idleSub,
                            false, false, "", "");
                    assertEquals(expectedIdleCarouselW, wAuto, 0.0,
                            "Carousel width must be invariant across rotation page=" + page + " style=" + style);
                    assertEquals(expectedIdleCarouselW, wLockStatus, 0.0,
                            "Carousel width must remain invariant when locked to STATUS style=" + style);
                    assertEquals(expectedIdleCarouselW, wLockRts, 0.0,
                            "Carousel width must remain invariant when locked to RTS_QUEUE style=" + style);
                }
                assertTrue(sawStatusPage && sawRtsPage, "Rotation timestamps must exercise both STATUS and RTS_QUEUE");

                // Verify STATUS-only (rotateEnabled=false) width is ALSO invariant across all FPS/Ping/Clock changes
                double statusOnlyW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, false, false, false, true, true, true,
                        idleTitle, idleSub, idleTitle, idleSub,
                        false, false, "", "");
                double statusStripW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.computeStableStatusStripWidth(true, true, true);
                double availIdleW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextAvailableWidth(style, expectedIdleCarouselW);
                double availStatusOnlyW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextAvailableWidth(style, statusOnlyW);

                for (int fps : sampleFps) {
                    for (int ping : samplePings) {
                        String clk = sampleClocks[(fps + Math.max(0, ping)) % sampleClocks.length];
                        double liveStripW = fBold.width(String.valueOf(fps))
                                + com.gtnhrts.ui.island.RtsDynamicIsland.Layout.STATUS_VAL_UNIT_GAP
                                + fTiny.width("FPS")
                                + com.gtnhrts.ui.island.RtsDynamicIsland.Layout.STATUS_SEP_ADVANCE
                                + fBold.width(ping >= 0 ? String.valueOf(ping) : "--")
                                + com.gtnhrts.ui.island.RtsDynamicIsland.Layout.STATUS_VAL_UNIT_GAP
                                + fTiny.width("ms")
                                + com.gtnhrts.ui.island.RtsDynamicIsland.Layout.STATUS_SEP_ADVANCE
                                + fBold.width(clk);
                        assertTrue(liveStripW <= statusStripW + 0.01,
                                "Live telemetry strip must fit within fixed stable strip for style=" + style);
                        assertTrue(statusStripW <= availIdleW + 0.01,
                                "Stable STATUS strip must fit idle carousel pill with zero truncation for style=" + style);
                        assertTrue(statusStripW <= availStatusOnlyW + 0.01,
                                "Stable STATUS strip must fit STATUS-only pill with zero truncation for style=" + style);
                        assertEquals(statusOnlyW,
                                com.gtnhrts.ui.island.RtsDynamicIsland.Layout.computeStableStatusPillWidth(style, true, true, true),
                                0.0, "STATUS-only width must be strictly constant (delta == 0) for style=" + style);
                    }
                }

                // Verify idle RTS_QUEUE page fits with zero ellipsis truncation across all 5 styles
                double idleContentW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.computeRtsContentWidth(idleTitle, idleSub);
                assertTrue(idleContentW <= availIdleW + 0.01,
                        "Idle RTS line must fit inside pill available text width for style=" + style);
                assertEquals(idleTitle, fBold.trim(idleTitle, (float) availIdleW),
                        "Idle title must not truncate for style=" + style);
                double subAvail = availIdleW - fBold.width(idleTitle)
                        - com.gtnhrts.ui.island.RtsDynamicIsland.Layout.RTS_TITLE_SUB_GAP - fReg.width("· ");
                assertEquals(idleSub, fReg.trim(idleSub, (float) subAvail),
                        "Idle subtitle must not truncate for style=" + style);
                if (style == 8) {
                    // Music Capsule reserves 36px on the right so text stays >=10px clear of the 6-bar equalizer at w-26
                    double textEndX = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextLeftOffset(style) + availIdleW;
                    assertTrue(textEndX <= expectedIdleCarouselW - 36.0 + 0.01,
                            "Music capsule text area must never encroach on right equalizer bars");
                }

                // 4. Active long-running task mode: width transitions smoothly once for the task mode,
                //    then stays strictly IDENTICAL (delta == 0) across progress/counter ticks & page rotations
                String jobTitle = "[RTS] 高炉耐热机械方块 x64";
                String[] jobSubs = {
                        "0% 0/12 · 并行1台",
                        "8% 1/12 · 并行2台",
                        "50% 6/12 · 并行3台",
                        "100% 12/12 · 并行4台"
                };
                double expectedJobW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        jobTitle, jobSubs[0], idleTitle, idleSub,
                        true, false, "", "");
                assertTrue(expectedJobW >= expectedIdleCarouselW,
                        "Long active task pill must be at least as wide as resting carousel pill for style=" + style);
                double availJobW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextAvailableWidth(style, expectedJobW);
                for (String sub : jobSubs) {
                    double stepW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                            style, true, false, false, true, true, true,
                            jobTitle, sub, idleTitle, idleSub,
                            true, false, "", "");
                    assertEquals(expectedJobW, stepW, 0.0,
                            "Active crafting job pill width must not jitter on progress change '" + sub + "' style=" + style);
                    assertTrue(com.gtnhrts.ui.island.RtsDynamicIsland.Layout.computeRtsContentWidth(jobTitle, sub) <= availJobW + 0.01,
                            "Active crafting job text '" + sub + "' must not truncate for style=" + style);
                }

                // Projection/Demolition & OreSim Miner live counter ticks also stay delta == 0
                double projW1 = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        "[RTS] 投影 5 · 拆除 0", "自建开 · AE2直拉", idleTitle, idleSub, true, false, "", "");
                double projW2 = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        "[RTS] 投影 120 · 拆除 15", "自建开 · AE2直拉", idleTitle, idleSub, true, false, "", "");
                assertEquals(projW1, projW2, 0.0, "Projection/demolition counter updates must keep delta == 0 style=" + style);

                double mineW1 = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        "[RTS 挖矿] 已挖 3", "挖掘铁矿脉", idleTitle, idleSub, true, false, "", "");
                double mineW2 = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        "[RTS 挖矿] 已挖 256", "挖掘铁矿脉", idleTitle, idleSub, true, false, "", "");
                assertEquals(mineW1, mineW2, 0.0, "OreSim miner counter updates must keep delta == 0 style=" + style);

                // 5. Priority notice mode switch: short notice holds steady at carouselW; long notice expands smoothly with zero truncation
                double shortNoticeW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        idleTitle, idleSub, idleTitle, idleSub, false, true, "HUD 状态", "已开启");
                assertEquals(expectedIdleCarouselW, shortNoticeW, 0.0,
                        "Short notice should stay at resting carousel width without shrinking twitch for style=" + style);

                String longNoticeTitle = "完成";
                String longNoticeVal = "已完成高炉多方块核心产线全流程自动规划校验";
                double longNoticeW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.resolveCollapsedTargetWidth(
                        style, true, false, false, true, true, true,
                        idleTitle, idleSub, idleTitle, idleSub, false, true, longNoticeTitle, longNoticeVal);
                assertTrue(longNoticeW > expectedIdleCarouselW,
                        "Long priority notice must expand smoothly beyond resting width for style=" + style);
                assertTrue(longNoticeW < com.gtnhrts.ui.island.RtsDynamicIsland.Layout.MAX_NOTICE_WIDTH,
                        "Sample long notice must fit below max notice cap for style=" + style);
                double availNoticeW = com.gtnhrts.ui.island.RtsDynamicIsland.Layout.pillTextAvailableWidth(style, longNoticeW);
                if (com.gtnhrts.ui.island.RtsDynamicIsland.Layout.collapsedHeightForStyle(style) <= 30.5) {
                    String inline = longNoticeTitle + " · " + longNoticeVal;
                    assertEquals(inline, fBold.trim(inline, (float) availNoticeW),
                            "Slim-style inline priority notice must not truncate for style=" + style);
                } else {
                    assertEquals(longNoticeTitle, fTiny.trim(longNoticeTitle, (float) availNoticeW),
                            "Tall-style priority notice title must not truncate for style=" + style);
                    assertEquals(longNoticeVal, fBold.trim(longNoticeVal, (float) availNoticeW),
                            "Tall-style priority notice value must not truncate for style=" + style);
                }
            }

            // 6. Both TRM Dark & TRM Light themes expose clean distinct pill surface, ink, muted, and divider colors
            RtsTheme.Palette darkPal = RtsTheme.byId("trm-dark").base;
            RtsTheme.Palette lightPal = RtsTheme.byId("trm-light").base;
            assertNotEquals(darkPal.trmSurface(), darkPal.ink);
            assertNotEquals(darkPal.trmSurface(), darkPal.trmHairline());
            assertNotEquals(lightPal.trmSurface(), lightPal.ink);
            assertNotEquals(lightPal.trmSurface(), lightPal.trmLine());
            assertNotEquals(darkPal.trmChipNeutralBg(), darkPal.ink);
            assertNotEquals(lightPal.trmChipNeutralBg(), lightPal.ink);
        } finally {
            RtsConfig.uiIslandRotate = prevRotate;
            MuoniumIslandBridge.setLockedPage(null);
        }
    }

    @Test
    void pass6QuantityPickerAndBuilder3DHudLogicChecks() {
        // 1. Quantity Picker pure-Java numeric sanitization, parsing, stepping & clamping (zero MC/LWJGL refs)
        assertArrayEquals(new int[] { 1, 8, 16, 32, 64, 128, 256 },
                com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.QUICK_PRESETS);
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.clamp(-10));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.clamp(0));
        assertEquals(64, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.clamp(64));
        assertEquals(9999, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.clamp(50000));

        assertEquals("", com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.sanitizeInput(null));
        assertEquals("", com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.sanitizeInput("abc"));
        assertEquals("64", com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.sanitizeInput("0064"));
        assertEquals("1234", com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.sanitizeInput("12a34b56"));
        assertEquals("0", com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.sanitizeInput("000"));

        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity(null));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity(""));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity("0"));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity("abc"));
        assertEquals(16, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity("16xyz"));
        assertEquals(9999, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.parseQuantity("99999"));

        assertEquals(2, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.stepQuantity("1", 1));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.stepQuantity("1", -1));
        assertEquals(17, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.stepQuantity("1", 16));
        assertEquals(1, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.stepQuantity("10", -16));
        assertEquals(9999, com.gtnhrts.ui.screen.LiquidOverlays.QuantityMath.stepQuantity("9990", 64));

        // 2. Global HUD toast bus (thread-safe, consumes once, ignores blank messages)
        com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.clearForTest();
        assertNull(com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.poll());
        com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.post("   ");
        assertNull(com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.poll());
        com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.post("  已撤回 4 个投影  ");
        assertEquals("已撤回 4 个投影", com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.poll());
        assertNull(com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.poll(), "Toast must be consumed once");

        // 3. Empty hotbar slot clearing & placement preview gating
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.shouldClearControllerOnHotbarSlot(false));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.shouldClearControllerOnHotbarSlot(true));

        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(true, true, false, false, false));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(true, false, false, false, false),
                "Empty hotbar slot must block placement preview");
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(false, true, false, false, false),
                "Non-placement tools must block cyan placement preview");
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(true, true, true, false, false),
                "Blueprint capture mode must block placement preview");
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(true, true, false, true, false),
                "Selected blueprint must block placement preview");
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isPlacementPreviewAllowed(true, true, false, false, true),
                "Active region draft must block placement preview");

        // 4. Region preview color mapping (Route 5/6 drafts + autonomous Tool.REGION)
        assertEquals("whitelist", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft("STORAGE_WHITELIST", "blacklist"));
        assertEquals("blacklist", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft("STORAGE_BLACKLIST", "whitelist"));
        assertEquals("passive", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft("PASSIVE_PROTECTION", "whitelist"));
        assertEquals("line", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft("PRODUCTION_LINE", "whitelist"));
        assertEquals("line", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft(null, "line"));
        assertEquals("whitelist", com.gtnhrts.ui.screen.Builder3DHud.HudLogic.regionColorKindForDraft(null, "invalid"));

        // 5. Unified 4-tool 3D box selection mode routing & blueprint click-again deselect
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("DEMOLISH", "BOX", false, "BOX", "whitelist", false));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("DEMOLISH", "SINGLE", false, "BOX", "whitelist", false));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("BLUEPRINT", "SINGLE", true, "BOX", "whitelist", false));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("BLUEPRINT", "SINGLE", false, "BOX", "whitelist", false));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("CULLING", "SINGLE", false, "SINGLE", "whitelist", false));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("REGION", "SINGLE", false, "BOX", "whitelist", false));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("REGION", "SINGLE", false, "SINGLE", "whitelist", false));
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("REGION", "SINGLE", false, "SINGLE", "line", false),
                "Production line region drafting must always use 3D box selection");
        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("REGION", "SINGLE", false, "SINGLE", "whitelist", true),
                "Active RegionDrawDraft must always force 3D box selection");
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.isAreaBoxMode("SINGLE", "BOX", false, "BOX", "whitelist", false));

        assertTrue(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.shouldDeselectBlueprintOnClick("ebf.nbt", "ebf.nbt"));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.shouldDeselectBlueprintOnClick("ebf.nbt", "lcr.nbt"));
        assertFalse(com.gtnhrts.ui.screen.Builder3DHud.HudLogic.shouldDeselectBlueprintOnClick("", ""));
    }
}
