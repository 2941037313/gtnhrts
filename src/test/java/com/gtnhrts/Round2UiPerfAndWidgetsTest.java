package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.projection.RtsPlannerLinePanel;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.ImeFocusBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 verification suite for Round-2 Slice 4:
 * 2-level paged CJK {@link RtsTrueTypeFont} lookup/width/wrap/slice, {@link LiquidWidgets}
 * {@code TextEditPolicy} &amp; interactive scrollbar drag math, {@link RtsPlannerLinePanel.ScrollMath}
 * 2-column clamping &amp; hitbox width, {@link LiquidGlassRenderer} primitive donut hash &amp;
 * scissor overflow symmetry, {@link StorageAccessConfig#getRevision()}, {@link NeiBridge.KeyRoutingPolicy},
 * {@link LiquidCommanderScreen.TreeFilterPolicy}, and 1-to-1 {@code en_US.lang}/{@code zh_CN.lang} parity.
 *
 * <p>Strictly zero {@code net.minecraft.*} or {@code org.lwjgl.*} imports.</p>
 */
class Round2UiPerfAndWidgetsTest {

    @Test
    void trueTypeFontTwoLevelCjkGlyphPagesAtlasSizingVisibleSliceAndRegexFreeWrap() {
        // 1. Fast array-backed font table returns identical singleton instances without string key churn
        RtsTrueTypeFont regA = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont regB = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont boldHero = RtsTrueTypeFont.bold(19.0f);
        RtsTrueTypeFont boldMid = RtsTrueTypeFont.bold(14.5f);
        RtsTrueTypeFont monoBold = RtsTrueTypeFont.mono(12.0f, true);
        assertSame(regA, regB);
        assertSame(boldHero, RtsTrueTypeFont.bold(19.0f));
        assertSame(monoBold, RtsTrueTypeFont.mono(12.0f, true));

        // 2. Atlas memory optimization: 512x512 for mono and >=14.5f heading fonts; 1024x1024 for CJK body fonts
        assertEquals(1024, regA.getAtlasSizeForTest(), "Dense CJK body font (<14.5f) should keep 1024x1024 atlas");
        assertEquals(512, boldMid.getAtlasSizeForTest(), "Heading font >=14.5f must use compact 512x512 atlas");
        assertEquals(512, boldHero.getAtlasSizeForTest(), "Hero font 19.0f must use compact 512x512 atlas");
        assertEquals(512, monoBold.getAtlasSizeForTest(), "Monospace font must use compact 512x512 atlas");

        // 3. 2-level BMP glyph page rasterization across ASCII, CJK, and geometric UI symbols
        RtsTrueTypeFont probeFont = RtsTrueTypeFont.regular(13.5f);
        int beforeCount = RtsTrueTypeFont.getCachedGlyphCountForTest(probeFont);
        String sample = "GTNH-RTS 工业高炉多方块与无线终端 [▾][▸] ✓…";
        int added = probeFont.prewarmChars(sample);
        int afterCount = RtsTrueTypeFont.getCachedGlyphCountForTest(probeFont);
        assertEquals(beforeCount + added, afterCount);
        assertEquals(0, probeFont.prewarmChars(sample), "Second prewarm of identical CJK/symbol chars must hit 2-level glyphPages");

        char widestDigit = probeFont.widestDigitChar();
        assertTrue(widestDigit >= '0' && widestDigit <= '9');
        assertEquals(widestDigit, probeFont.widestDigitChar(), "widestDigitChar() must return cached digit");

        // 4. width(s) matches widthRange(s, 0, len) and survives >2048 entries via 2-generation swap
        float fullW = probeFont.width(sample);
        assertTrue(fullW > 40.0f);
        assertEquals(fullW, probeFont.widthRange(sample, 0, sample.length()), 1.0E-3f);
        assertEquals(0.0f, probeFont.widthRange(sample, 5, 5), 0.0f);
        float subW = probeFont.widthRange(sample, 9, 15);
        assertEquals(probeFont.width(sample.substring(9, 15)), subW, 1.0E-3f);

        for (int i = 0; i < 2200; i++) {
            assertTrue(probeFont.width("缓存压力测试条目#" + i) > 10.0f);
        }
        // Hot string measured before generation swap is promoted cleanly from widthGenPrev with identical width
        assertEquals(fullW, probeFont.width(sample), 1.0E-3f);

        // 5. O(N) computeVisibleSlice keeps caret inside viewport without O(N^2) substring loops
        long fitsAll = probeFont.computeVisibleSlice("短文本ABC", 6, 300.0f);
        assertEquals(0, (int) (fitsAll >>> 32));
        assertEquals(6, (int) fitsAll);

        String longInput = "gregtech:gt.blockmachines_multiblock_vacuum_freezer_controller_tier_ev_0123456789";
        for (int caret : new int[] { 0, 18, 42, longInput.length() }) {
            long slice = probeFont.computeVisibleSlice(longInput, caret, 110.0f);
            int s = (int) (slice >>> 32);
            int e = (int) slice;
            assertTrue(s >= 0 && s < e && e <= longInput.length(), "Invalid slice [" + s + "," + e + ")");
            assertTrue(caret >= s && caret <= e, "Visible slice [" + s + "," + e + "] must contain caret=" + caret);
            assertTrue(probeFont.widthRange(longInput, s, e) <= 110.0f + 1.0E-2f,
                    "Visible slice width must fit within maxWidth");
        }

        // 6. Regex-free wrap() handles CRLF/LF, empty lines, ASCII word breaks, CJK runs, and maxLines ellipsis
        List<String> lines = probeFont.wrap(
                "第一段包含很长的中文工业产线描述需要自动折行\r\n\nSecond line wraps cleanly at ASCII spaces without regex split and truncates last line",
                120.0f, 5);
        assertEquals(5, lines.size());
        assertTrue(lines.contains(""), "Blank paragraph after CRLF+LF must be preserved, got: " + lines);
        assertTrue(lines.get(4).endsWith("…"), "Last line exceeding maxLines must end with ellipsis, got: " + lines.get(4));
        for (String ln : lines) {
            if (!ln.isEmpty()) {
                assertTrue(probeFont.width(ln) <= 120.0f + 1.0f, "Wrapped line exceeded maxWidth: '" + ln + "'");
            }
        }
    }

    @Test
    void textEditPolicyAndTextInputErgonomicsSupportCaretDeleteCtrlBackspaceClearAndScrollbarDrag() {
        // 1. Pure TextEditPolicy: caret navigation, mid-string insert, Backspace vs Delete, Ctrl+Backspace, Paste
        LiquidWidgets.TextEditPolicy.EditState st = new LiquidWidgets.TextEditPolicy.EditState("hello world_123", 15, false);

        // Ctrl+Backspace deletes trailing word "world_123" -> leaves "hello "
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\b', LiquidWidgets.TextEditPolicy.KEY_BACK, true, 64);
        assertEquals("hello ", st.value);
        assertEquals(6, st.caretPos);

        // Home -> caret 0; forward Delete removes 'h'; typing 'H' inserts at 0 -> "Hello "
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_HOME, false, 64);
        assertEquals(0, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_DELETE, false, 64);
        assertEquals("ello ", st.value);
        assertEquals(0, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, 'H', 0, false, 64);
        assertEquals("Hello ", st.value);
        assertEquals(1, st.caretPos);

        // End -> caret at 6; paste multiline string -> sanitizes newlines & respects maxLen
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_END, false, 64);
        assertEquals(6, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyPaste(st, "GTNH\r\n2.9", 14);
        assertEquals("Hello GTNH 2.9", st.value);
        assertEquals(14, st.caretPos);

        // Left x4 -> caret before " 2.9" (index 10); Backspace removes 'H' (index 9), Delete removes ' ' (index 9)
        for (int i = 0; i < 4; i++) {
            st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_LEFT, false, 64);
        }
        assertEquals(10, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\b', LiquidWidgets.TextEditPolicy.KEY_BACK, false, 64);
        assertEquals("Hello GTN 2.9", st.value);
        assertEquals(9, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_DELETE, false, 64);
        assertEquals("Hello GTN2.9", st.value);
        assertEquals(9, st.caretPos);

        // Ctrl+Left jumps to start of "GTN2", Ctrl+Right jumps past word
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_LEFT, true, 64);
        assertEquals(6, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_RIGHT, true, 64);
        assertEquals(10, st.caretPos);

        // Linux/Windows Ctrl+Backspace ASCII 127 DEL char also deletes word
        st = LiquidWidgets.TextEditPolicy.applyKey(st, (char) 127, 0, false, 64);
        assertEquals("Hello .9", st.value);

        // 2. Live LiquidWidgets TextInput: Right-click clear, clickable 'x' clear button, and mid-caret typing
        LiquidWidgets ui = new LiquidWidgets();
        ui.beginFrame();
        final int[] changeCount = { 0 };
        LiquidWidgets.TextInput input = ui.registerInput("search_box", "铝土矿脉", "搜索...", 32);
        input.onChange = () -> changeCount[0]++;
        input.lastX = 100;
        input.lastY = 50;
        input.lastW = 200;
        input.lastH = 30;
        input.visibleThisFrame = true;
        input.clearButtonVisible = true;

        // Right-click (button == 1) inside TextInput clears immediately and focuses input!
        assertTrue(ui.handleMouseClicked(140, 65, 1));
        assertEquals("search_box", ui.getFocusedInputId());
        assertEquals("", input.value);
        assertEquals(0, input.caretPos);
        assertEquals(1, changeCount[0]);

        // Type "AC", move Left, type "B" -> "ABC"
        assertTrue(ui.handleKeyTyped('A', 0, false));
        assertTrue(ui.handleKeyTyped('C', 0, false));
        assertTrue(ui.handleKeyTyped('\0', LiquidWidgets.TextEditPolicy.KEY_LEFT, false));
        assertEquals(1, input.caretPos);
        assertTrue(ui.handleKeyTyped('B', 0, false));
        assertEquals("ABC", input.value);
        assertEquals(2, input.caretPos);

        // Left-click (button == 0) on trailing 'x' clear zone [x+w-24 .. x+w) clears text!
        input.clearButtonVisible = true;
        assertTrue(ui.handleMouseClicked(290, 65, 0));
        assertEquals("", input.value);
        assertEquals(0, input.caretPos);

        // Deferred tooltip lifecycle
        ui.deferTooltip("打开设置", 120, 40);
        assertEquals("打开设置", ui.getDeferredTooltipText());
        ui.beginModalLayer();
        assertNull(ui.getDeferredTooltipText(), "Opening modal layer must clear underlying deferred tooltips");

        // 3. ScrollBarMath & live interactive scrollbar thumb drag + track click
        assertEquals(20.0, LiquidWidgets.ScrollBarMath.computeThumbHeight(200, 10, 100), 1.0E-4);
        assertEquals(18.0, LiquidWidgets.ScrollBarMath.computeThumbHeight(100, 1, 500), 1.0E-4,
                "Scrollbar thumb height must never shrink below 18px");
        assertEquals(50.0, LiquidWidgets.ScrollBarMath.computeThumbY(50, 200, 0, 10, 100), 1.0E-4);
        assertEquals(230.0, LiquidWidgets.ScrollBarMath.computeThumbY(50, 200, 90, 10, 100), 1.0E-4);

        ui.beginFrame();
        int curScroll = ui.registerScrollRegion("catalog_list", 20, 50, 300, 200, 100, 10); // maxScroll = 90
        assertEquals(0, curScroll);
        ui.registerScrollBarHeadless("catalog_list", 315, 50, 200, curScroll, 10, 100);

        // Grab thumb near top (y=55, grabOffset=5) and drag halfway down (travel=180 -> y=145 => frac=0.5 => scroll=45)
        assertTrue(ui.handleMouseClicked(316, 55, 0));
        assertEquals(0, ui.getScrollOffset("catalog_list"));
        ui.handleMouseDragged(316, 145);
        assertEquals(45, ui.getScrollOffset("catalog_list"));
        ui.handleMouseDragged(316, 400);
        assertEquals(90, ui.getScrollOffset("catalog_list"), "Scrollbar drag must clamp at maxScroll");
        ui.handleMouseReleased();
        ui.handleMouseDragged(316, 60);
        assertEquals(90, ui.getScrollOffset("catalog_list"), "Mouse move after release must not drag scrollbar");
    }

    @Test
    void plannerLineTwoColumnScrollMathAndEmbeddedColumnHitboxWidthStayExact() {
        // 1-column vs 2-column visual row count
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(0, 2));
        assertEquals(10, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(10, 1));
        assertEquals(5, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(10, 2));
        assertEquals(6, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(11, 2));

        // 2-column maxScroll: 10 items in 2 cols = 5 visual rows; with 3 visible rows -> maxScroll = 2 (NOT 7!)
        assertEquals(2, RtsPlannerLinePanel.ScrollMath.computeMaxScroll(10, 2, 3));
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.computeMaxScroll(6, 2, 3));
        assertEquals(2, RtsPlannerLinePanel.ScrollMath.clampScrollOffset(99, 10, 2, 3));
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.clampScrollOffset(-5, 10, 2, 3));

        // Embedded column width subtracts (scrollbarW + 4) whenever maxRowScroll > 0 so right column never overlaps scrollbar
        int wNoScroll = RtsPlannerLinePanel.ScrollMath.computeEmbeddedColWidth(400, 2, 0, 5);
        int wWithScroll = RtsPlannerLinePanel.ScrollMath.computeEmbeddedColWidth(400, 2, 3, 5);
        assertTrue(wWithScroll < wNoScroll, "Scrollable 2-col grid must reserve right scrollbar gutter");
        assertEquals((400 - 4 - 4) / 2, wNoScroll);
        assertEquals((400 - 2 - 9 - 4) / 2, wWithScroll);
    }

    @Test
    void liquidGlassDonutHashAndScissorClipOverflowSymmetryHold() {
        // 1. Primitive 64-bit FNV-1a Donut Ring cache key sensitivity & determinism
        int[] valsA = { 12, 8, 4, 2 };
        int[] colsA = { 0xFF38BDF8, 0xFF22C55E, 0xFFF59E0B, 0xFFEF4444 };
        long h1 = LiquidGlassRenderer.computeDonutHash(108, 14, 0x3894A3B8, valsA, colsA);
        long h2 = LiquidGlassRenderer.computeDonutHash(108, 14, 0x3894A3B8, valsA.clone(), colsA.clone());
        assertEquals(h1, h2);
        assertNotEquals(h1, LiquidGlassRenderer.computeDonutHash(110, 14, 0x3894A3B8, valsA, colsA));
        assertNotEquals(h1, LiquidGlassRenderer.computeDonutHash(108, 16, 0x3894A3B8, valsA, colsA));
        assertNotEquals(h1, LiquidGlassRenderer.computeDonutHash(108, 14, 0x5594A3B8, valsA, colsA));
        assertNotEquals(h1, LiquidGlassRenderer.computeDonutHash(108, 14, 0x3894A3B8, new int[] { 12, 9, 4, 2 }, colsA));
        assertNotEquals(h1, LiquidGlassRenderer.computeDonutHash(108, 14, 0x3894A3B8, valsA,
                new int[] { 0xFF38BDF8, 0xFF22C55E, 0xFFF59E0B, 0xFFFFFFFF }));
        // Negative segment counts clamp cleanly to 0
        assertEquals(
                LiquidGlassRenderer.computeDonutHash(96, 12, 0x22FFFFFF, new int[] { 0, 5 }, new int[] { 1, 2 }),
                LiquidGlassRenderer.computeDonutHash(96, 12, 0x22FFFFFF, new int[] { -7, 5 }, new int[] { 1, 2 }));

        // 2. Scissor pushClipRectPure / popClipRectPure intersection & >32 overflow depth symmetry
        LiquidGlassRenderer.resetFrameState();
        assertEquals(0, LiquidGlassRenderer.getClipDepth());

        // Outer clip: [100, 50, 400, 300] at 2x DPR on 1920x1080 -> physical [200, 1080-700=380, 800, 600]
        int[] outer = LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 100, 50, 400, 300);
        assertArrayEquals(new int[] { 200, 380, 800, 600 }, outer);
        assertEquals(1, LiquidGlassRenderer.getClipDepth());

        // Nested child partially outside parent -> strictly intersected to parent bounds
        int[] inner = LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 50, 100, 200, 100);
        // Child physical raw: x=[100..500], y=[1080-400=680 .. 1080-200=880]; intersected x=[200..500], y=[680..880]
        assertArrayEquals(new int[] { 200, 680, 300, 200 }, inner);
        assertEquals(2, LiquidGlassRenderer.getClipDepth());

        // Push 38 MORE nested clips (total depth = 40 > CLIP_STACK.length 32!)
        for (int i = 0; i < 38; i++) {
            LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 120, 110, 100, 80);
        }
        assertEquals(40, LiquidGlassRenderer.getClipDepth(),
                "Overflow pushes beyond 32 must still increment clipDepth so popClip stays 1:1 symmetric");

        // Pop 39 times: scissor MUST remain non-null (active) the entire way down to depth 1!
        for (int expectedRem = 39; expectedRem >= 1; expectedRem--) {
            int[] restored = LiquidGlassRenderer.popClipRectPure();
            assertNotNull(restored, "Scissor must remain active at remaining depth=" + expectedRem);
            assertEquals(expectedRem, LiquidGlassRenderer.getClipDepth());
        }
        assertArrayEquals(new int[] { 200, 380, 800, 600 },
                LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 0, 0, 960, 540));
        assertNotNull(LiquidGlassRenderer.popClipRectPure()); // back to depth 1
        // Final pop empties stack cleanly -> returns null and depth == 0
        assertNull(LiquidGlassRenderer.popClipRectPure());
        assertEquals(0, LiquidGlassRenderer.getClipDepth());
    }

    @Test
    void storageAccessConfigRevisionIncrementsOnEveryMutation(@TempDir Path tempDir) {
        File cfgFile = tempDir.resolve("storage_access.properties").toFile();
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(cfgFile);
        int r0 = cfg.getRevision();

        cfg.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        int r1 = cfg.getRevision();
        assertTrue(r1 > r0);

        cfg.setStorageScanRadius(96);
        int r2 = cfg.getRevision();
        assertTrue(r2 > r1);

        cfg.setStorageScanVerticalRadius(24);
        int r3 = cfg.getRevision();
        assertTrue(r3 > r2);

        BlockPos3 chestPos = new BlockPos3(16, 64, -32);
        cfg.addWhitelistBlock(chestPos);
        int r4 = cfg.getRevision();
        assertTrue(r4 > r3);

        cfg.removeWhitelistBlock(chestPos);
        int r5 = cfg.getRevision();
        assertTrue(r5 > r4);

        cfg.addBlacklistRegion(new PassiveBlacklistStore.Region("屏蔽区", 0, 60, 0, 10, 70, 10));
        int r6 = cfg.getRevision();
        assertTrue(r6 > r5);

        cfg.clearBlacklist();
        int r7 = cfg.getRevision();
        assertTrue(r7 > r6);

        cfg.setAllowAe2WirelessInWhitelistMode(false);
        int r8 = cfg.getRevision();
        assertTrue(r8 > r7);

        // Reloading persisted state into a fresh isolated instance loads from disk and increments revision above initial 1
        StorageAccessConfig reloaded = StorageAccessConfig.createIsolatedForTest(cfgFile);
        assertTrue(reloaded.getRevision() > 1);
        assertEquals(StorageAccessConfig.StorageFilterMode.WHITELIST, reloaded.getFilterMode());
        assertEquals(96, reloaded.getStorageScanRadius());
    }

    @Test
    void commanderKeyRoutingRecipeTreeFilterGlobalSearchAndIslandLerpPoliciesHold() {
        int esc = 1;
        int keyE = 18;
        int keyR = 19;

        // 1. Esc on focused NEI search/quantity blurs NEI instead of closing Commander; 'E' while typing in NEI never closes!
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.UNFOCUS_NEI_TEXT,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(esc, keyE, true, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.BLOCK_CLOSE_WHILE_TYPING,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyE, keyE, true, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.DELEGATE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyR, keyE, true, false, false, false));

        // 2. Esc closes open popup/modal first; when idle, both Esc and E trigger smooth animated island close
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.CLOSE_POPUP_OR_MODAL,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(esc, keyE, false, false, true, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.CLOSE_POPUP_OR_MODAL,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(esc, keyE, false, false, false, true));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.ANIMATED_CLOSE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(esc, keyE, false, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.ANIMATED_CLOSE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyE, keyE, false, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.DELEGATE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyE, keyE, false, true, false, false),
                "Typing 'e' inside an RTS TextInput must never close Commander");
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.DELEGATE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyE, keyE, false, false, false, true),
                "Pressing 'E' while Settings modal is open must not close Commander");

        // 3. Recipe Tree collapsible branches & "仅展开缺料分支" (missingOnly) filter
        ItemKey circuit = ItemKey.of("gregtech:gt.metaitem.01", 32701, "电子电路");
        ItemKey board = ItemKey.of("gregtech:gt.metaitem.01", 32710, "电路板");
        ItemKey wire = ItemKey.of("gregtech:gt.metaitem.01", 19035, "红合金导线");
        ItemKey resin = ItemKey.of("IC2:itemHarz", 0, "粘性树脂");

        RecipeTreeNode wireStock = RecipeTreeNode.fromStock(wire, 6, false);
        RecipeTreeNode missingResin = RecipeTreeNode.missingLeaf(resin, 2, 0, false, "缺少 2");
        RecipeTreeNode boardBranch = new RecipeTreeNode(board, 1, 0, 1, null, null, 1, false, false, "组装",
                Arrays.asList(wireStock, missingResin));
        RecipeTreeNode okSibling = RecipeTreeNode.fromStock(ItemKey.of("minecraft:iron_ingot", 0, "铁锭"), 2, false);
        RecipeTreeNode root = new RecipeTreeNode(circuit, 1, 0, 1, null, null, 1, false, false, "合成",
                Arrays.asList(boardBranch, okSibling));

        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> fullFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(root, Collections.<String>emptySet(), false);
        assertEquals(5, fullFlat.size());
        assertEquals("0", fullFlat.get(0).path);
        assertEquals("0/0", fullFlat.get(1).path);
        assertTrue(fullFlat.get(1).expandable && !fullFlat.get(1).collapsed);

        // Collapsing "0/0" hides wireStock & missingResin, leaving [root, boardBranch(collapsed), okSibling]
        Set<String> collapsed = new HashSet<>(Collections.singletonList("0/0"));
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> collapsedFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(root, collapsed, false);
        assertEquals(3, collapsedFlat.size());
        assertTrue(collapsedFlat.get(1).collapsed);

        // missingOnly=true prunes okSibling & wireStock, keeping only [root -> boardBranch -> missingResin]
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> missingFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(root, Collections.<String>emptySet(), true);
        assertEquals(3, missingFlat.size());
        assertSame(root, missingFlat.get(0).node);
        assertSame(boardBranch, missingFlat.get(1).node);
        assertSame(missingResin, missingFlat.get(2).node);

        // Tree with zero missing nodes under missingOnly=true collapses cleanly to [root] (size == 1)
        RecipeTreeNode allReadyRoot = new RecipeTreeNode(circuit, 1, 0, 1, null, null, 1, false, false, "就绪",
                Collections.singletonList(okSibling));
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> readyMissingFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(allReadyRoot, Collections.<String>emptySet(), true);
        assertEquals(1, readyMissingFlat.size());
        assertFalse(readyMissingFlat.get(0).expandable);

        // 4. GlobalSearchPolicy matches Chinese/English route keywords across console routes
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("ORESIM", "矿脉与油田雷达", "seed"));
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("STORAGE", "站点与箱子名单", "ae2"));
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("SPECIAL", "农业 · 养蜂 · TC4", "crops"));
        assertFalse(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("HOME", "基地总览与工作流", "unrelated_xyz"));

        // 5. Dynamic Island frame-rate-independent exponential lerp & 140ms notice fade-in/out
        double w60 = 200.0;
        for (int i = 0; i < 3; i++) {
            w60 += (320.0 - w60) * RtsDynamicIsland.Layout.computeLerpFactor(0.05 / 3.0);
        }
        double w240 = 200.0;
        for (int i = 0; i < 12; i++) {
            w240 += (320.0 - w240) * RtsDynamicIsland.Layout.computeLerpFactor(0.05 / 12.0);
        }
        assertEquals(w60, w240, 1.0E-6, "Island width exponential lerp must be strictly frame-rate-independent");
        assertEquals(0.0f, RtsDynamicIsland.Layout.computeNoticeAlpha(1000L, 1000L, 3000L), 1.0E-4f);
        assertEquals(0.5f, RtsDynamicIsland.Layout.computeNoticeAlpha(1070L, 1000L, 3000L), 1.0E-2f);
        assertEquals(1.0f, RtsDynamicIsland.Layout.computeNoticeAlpha(1500L, 1000L, 3000L), 1.0E-4f);
        assertEquals(0.5f, RtsDynamicIsland.Layout.computeNoticeAlpha(2930L, 1000L, 3000L), 1.0E-2f);
        assertEquals(0.0f, RtsDynamicIsland.Layout.computeNoticeAlpha(3000L, 1000L, 3000L), 1.0E-4f);
    }

    @Test
    void langKeyParityAndZeroAllocSourceGuardsHold() throws Exception {
        // 1. Exact 1-to-1 key parity between en_US.lang and zh_CN.lang
        Map<String, String> en = parseLangFile("src/main/resources/assets/gtnhrts/lang/en_US.lang");
        Map<String, String> zh = parseLangFile("src/main/resources/assets/gtnhrts/lang/zh_CN.lang");
        assertFalse(en.isEmpty());
        assertTrue(en.containsKey("hud.gtnhrts.ready_stock_header"));
        assertTrue(en.containsKey("hud.gtnhrts.ready_stock_more"));
        assertTrue(zh.containsKey("hud.gtnhrts.ready_stock_header"));
        assertTrue(zh.containsKey("hud.gtnhrts.ready_stock_more"));

        Set<String> missingInZh = new HashSet<>(en.keySet());
        missingInZh.removeAll(zh.keySet());
        Set<String> missingInEn = new HashSet<>(zh.keySet());
        missingInEn.removeAll(en.keySet());
        assertTrue(missingInZh.isEmpty(), "Keys present in en_US.lang but missing in zh_CN.lang: " + missingInZh);
        assertTrue(missingInEn.isEmpty(), "Keys present in zh_CN.lang but missing in en_US.lang: " + missingInEn);
        assertEquals(en.keySet(), zh.keySet(), "en_US.lang and zh_CN.lang must have 100% identical key sets");

        // 2. Critical 60fps guard: StorageUiApi calls getReadableStorageCount(), NEVER getStorageContentsSnapshot()
        String storageUiSrc = readUtf8("src/main/java/com/gtnhrts/api/ui/StorageUiApi.java");
        assertTrue(storageUiSrc.contains("getReadableStorageCount()"),
                "StorageUiApi must query O(N) getReadableStorageCount()");
        assertFalse(storageUiSrc.contains("getStorageContentsSnapshot()"),
                "StorageUiApi must NEVER deep-clone getStorageContentsSnapshot() on UI render path");

        // 3. Source guards for StationRegistry 40m initial scan & read-only stock, UiScaleFrame GL restore, and Commander Esc/E
        String stationRegSrc = readUtf8("src/main/java/com/gtnhrts/world/StationRegistry.java");
        assertTrue(stationRegSrc.contains("Math.min(radius, 40)"),
                "StationRegistry incremental scan must cover 40m radius for Crafting Tables & Water Sources");
        assertTrue(stationRegSrc.contains("getAvailableStockReadOnly("));
        assertTrue(stationRegSrc.contains("StorageAccessConfig.get().getRevision()"));

        String scaleFrameSrc = readUtf8("src/main/java/com/gtnhrts/ui/glass/UiScaleFrame.java");
        assertTrue(scaleFrameSrc.contains("GL_DEPTH_WRITEMASK"));
        assertTrue(scaleFrameSrc.contains("prevBlend"));
        assertTrue(scaleFrameSrc.contains("getDepth()"));

        String dockSrc = readUtf8("src/main/java/com/gtnhrts/gui/UnifiedCommandDock.java");
        assertTrue(dockSrc.contains("getEffectiveStationCount()"));

        String commanderSrc = readUtf8("src/main/java/com/gtnhrts/ui/screen/LiquidCommanderScreen.java");
        assertTrue(commanderSrc.contains("NeiBridge.KeyRoutingPolicy.resolveCommanderKey("));
        assertTrue(commanderSrc.contains("NeiBridge.clearNeiTextFocus()"));
        assertTrue(commanderSrc.contains("requestAnimatedClose()"));
        assertTrue(commanderSrc.contains("RtsUiApi.get().getModVersion()"));
    }

    @Test
    void imeFocusBridgeDeduplicatesSdlPhysicalCharsAndSupportsChineseCommit() {
        // 1. Pure duplicate-physical-char policy under lwjgl3ify 3.x SDL_StartTextInput
        assertTrue(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('a', 30, false, true),
                "Physical printable key must be skipped when SDL text input is active");
        assertTrue(ImeFocusBridge.shouldSkipDuplicatePhysicalChar(' ', 57, false, true),
                "Physical spacebar must be skipped when SDL text input is active");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('a', 0, false, true),
                "SDL virtual char event (keyCode==0) must be inserted");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('高', 0, false, true),
                "CJK IME commit event (keyCode==0) must be inserted");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('\b', LiquidWidgets.TextEditPolicy.KEY_BACK, false, true),
                "Backspace control key must never be skipped");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar((char) 127, LiquidWidgets.TextEditPolicy.KEY_BACK, true, true),
                "Ctrl+Backspace ASCII 127 must never be skipped");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('a', 30, true, true),
                "Ctrl+A shortcut must never be skipped");
        assertFalse(ImeFocusBridge.shouldSkipDuplicatePhysicalChar('a', 30, false, false),
                "Legacy/headless mode without SDL text input must accept physical printable keys normally");

        // 2. Adapted keyCode normalizer & lwjgl3ify 3.0.x (textInputDepth) / 3.1+ (isTextInputActive) sensor
        assertEquals(0, ImeFocusBridge.normalizePhysicalKeyCode(0));
        assertEquals(30, ImeFocusBridge.normalizePhysicalKeyCode(30));
        assertEquals(0, ImeFocusBridge.normalizePhysicalKeyCode('中' + 256));
        assertTrue(ImeFocusBridge.resolveTextInputActive(Boolean.TRUE, null), "lwjgl3ify 3.1+ active method");
        assertFalse(ImeFocusBridge.resolveTextInputActive(Boolean.FALSE, 2), "Explicit method result takes precedence");
        assertTrue(ImeFocusBridge.resolveTextInputActive(null, 1), "GTNH 2.9.0 lwjgl3ify 3.0.x textInputDepth>0 fallback");
        assertFalse(ImeFocusBridge.resolveTextInputActive(null, 0), "GTNH 2.9.0 lwjgl3ify 3.0.x textInputDepth==0 inactive");
        assertFalse(ImeFocusBridge.resolveTextInputActive(null, null), "Legacy LWJGL2 / headless fallback inactive");

        // 3. End-to-end LiquidWidgets typing simulation under active SDL3 IME:
        //    physical 'a'(30) + SDL 'a'(0) + IME '高'(0) + IME '炉'(0) + physical 'b'(48) + SDL 'b'(0) -> "a高炉b"
        LiquidWidgets ui = new LiquidWidgets();
        ui.beginFrame();
        LiquidWidgets.TextInput search = ui.registerInput("global_search", "", "搜索...", 48);
        search.lastX = 20; search.lastY = 20; search.lastW = 240; search.lastH = 30;
        search.visibleThisFrame = true;
        assertTrue(ui.handleMouseClicked(40, 35, 0));
        assertEquals("global_search", ui.getFocusedInputId());

        assertTrue(ui.handleKeyTyped('a', 30, false, true)); // physical key -> consumed & skipped
        assertTrue(ui.handleKeyTyped('a', 0, false, true));  // SDL text -> inserted once
        assertTrue(ui.handleKeyTyped('高', 0, false, true)); // CJK IME commit -> inserted
        assertTrue(ui.handleKeyTyped('炉', 0, false, true)); // CJK IME commit -> inserted
        assertTrue(ui.handleKeyTyped('b', 48, false, true)); // physical key -> consumed & skipped
        assertTrue(ui.handleKeyTyped('b', 0, false, true));  // SDL text -> inserted once
        assertEquals("a高炉b", search.value, "SDL3 IME must insert Chinese cleanly without doubling ASCII");

        // Backspace & Ctrl+A still work while SDL3 IME is active
        assertTrue(ui.handleKeyTyped('\b', LiquidWidgets.TextEditPolicy.KEY_BACK, false, true));
        assertEquals("a高炉", search.value);
        assertTrue(ui.handleKeyTyped((char) 1, LiquidWidgets.TextEditPolicy.KEY_A, true, true));
        assertTrue(search.allSelected);
        assertTrue(ui.handleKeyTyped('铁', 0, false, true));
        assertEquals("铁", search.value);

        // releaseImeFocus clears focus cleanly
        ui.releaseImeFocus();
        assertNull(ui.getFocusedInputId());

        // 4. QuantityPicker & password inputs keep effective IME disabled so digits/tokens are never hijacked by CJK IME
        LiquidOverlays overlays = new LiquidOverlays();
        overlays.openQuantityPickerHeadless(ui, new ItemKey("minecraft:iron_ingot", 0), null);
        assertEquals("overlay_qty_input", ui.getFocusedInputId());
        LiquidWidgets.TextInput qty = ui.registerInput("overlay_qty_input", "1", "", 8);
        assertFalse(qty.imeEnabled, "Numeric QuantityPicker input must keep IME disabled");
        assertFalse(qty.isEffectiveImeEnabled());

        LiquidWidgets.TextInput apiKey = ui.registerInput("ai_key", "", "", 120);
        apiKey.password = true;
        assertFalse(apiKey.isEffectiveImeEnabled(), "Password inputs must automatically suppress OS CJK IME");
    }

    private static Map<String, String> parseLangFile(String relPath) throws Exception {
        List<String> lines = Files.readAllLines(Paths.get(relPath), StandardCharsets.UTF_8);
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int eq = raw.indexOf('=');
            assertTrue(eq > 0, "Malformed lang line in " + relPath + ":" + (i + 1) + " -> " + raw);
            String key = raw.substring(0, eq).trim();
            String val = raw.substring(eq + 1);
            assertFalse(val.isEmpty(), "Empty translation value for key '" + key + "' in " + relPath);
            assertNull(map.put(key, val), "Duplicate key '" + key + "' in " + relPath);
        }
        return map;
    }

    private static String readUtf8(String relPath) throws Exception {
        return new String(Files.readAllBytes(Paths.get(relPath)), StandardCharsets.UTF_8);
    }
}
