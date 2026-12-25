package com.gtnhrts;

import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.ImeFocusBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.world.BlockPos3;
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
 * 第 2 轮切片 4 纯 Java 无头 JUnit 5 验证测试套件：
 * 二级分页中日韩字体 {@link RtsTrueTypeFont} 查找/测宽/折行/可视切片、{@link LiquidWidgets}
 * {@code TextEditPolicy} 文本编辑策略与可拖拽滚动条数学计算、{@link RtsPlannerLinePanel.ScrollMath}
 * 双列滚动限幅与碰撞宽度、{@link LiquidGlassRenderer} 64 位原生圆环哈希与裁剪栈溢出对称性、
 * {@link StorageAccessConfig#getRevision()}、{@link NeiBridge.KeyRoutingPolicy}、
 * {@link LiquidCommanderScreen.TreeFilterPolicy}，以及中英文语言文件一对一完整性校验。
 *
 * <p>严格零 Minecraft 或 LWJGL 类导入依赖。</p>
 */
class Round2UiPerfAndWidgetsTest {

    @Test
    void trueTypeFontTwoLevelCjkGlyphPagesAtlasSizingVisibleSliceAndRegexFreeWrap() {
        // 1. 基于定长数组的字体缓存表直接返回同一单例实例，零字符串拼接分配
        RtsTrueTypeFont regA = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont regB = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont boldHero = RtsTrueTypeFont.bold(19.0f);
        RtsTrueTypeFont boldMid = RtsTrueTypeFont.bold(14.5f);
        RtsTrueTypeFont monoBold = RtsTrueTypeFont.mono(12.0f, true);
        assertSame(regA, regB);
        assertSame(boldHero, RtsTrueTypeFont.bold(19.0f));
        assertSame(monoBold, RtsTrueTypeFont.mono(12.0f, true));

        // 2. 字形图集内存分级优化：等宽字体与 >=14.5f 大字号标题用 512x512；中日韩正文字体用 1024x1024
        assertEquals(1024, regA.getAtlasSizeForTest(), "Dense CJK body font (<14.5f) should keep 1024x1024 atlas");
        assertEquals(512, boldMid.getAtlasSizeForTest(), "Heading font >=14.5f must use compact 512x512 atlas");
        assertEquals(512, boldHero.getAtlasSizeForTest(), "Hero font 19.0f must use compact 512x512 atlas");
        assertEquals(512, monoBold.getAtlasSizeForTest(), "Monospace font must use compact 512x512 atlas");

        // 3. 覆盖 ASCII、中日韩汉字与几何 UI 符号的二级 BMP 字形页按需光栅化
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

        // 4. width(s) 与 widthRange(s, 0, len) 结果一致，并通过双代交替缓存平稳承载超过 2048 条记录
        float fullW = probeFont.width(sample);
        assertTrue(fullW > 40.0f);
        assertEquals(fullW, probeFont.widthRange(sample, 0, sample.length()), 1.0E-3f);
        assertEquals(0.0f, probeFont.widthRange(sample, 5, 5), 0.0f);
        float subW = probeFont.widthRange(sample, 9, 15);
        assertEquals(probeFont.width(sample.substring(9, 15)), subW, 1.0E-3f);

        for (int i = 0; i < 2200; i++) {
            assertTrue(probeFont.width("缓存压力测试条目#" + i) > 10.0f);
        }
        // 世代切换前测算过的热点字符串可从上一代缓存 widthGenPrev 无损晋升并保持宽度完全一致
        assertEquals(fullW, probeFont.width(sample), 1.0E-3f);

        // 5. O(N) 复杂度的 computeVisibleSlice 将光标保持在可视区内，彻底消除 O(N^2) 子串截取循环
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

        // 6. 无正则的 wrap() 正确处理 CRLF/LF 换行、空行、英文单词断行、中日韩连续文本及最大行数省略号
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
        // 1. 纯文本编辑策略 TextEditPolicy：光标移动、中间插入、退格与向后删除、Ctrl+退格删词、剪贴板粘贴
        LiquidWidgets.TextEditPolicy.EditState st = new LiquidWidgets.TextEditPolicy.EditState("hello world_123", 15, false);

        // Ctrl+Backspace 一次性删掉末尾单词 "world_123" -> 留下 "hello "
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\b', LiquidWidgets.TextEditPolicy.KEY_BACK, true, 64);
        assertEquals("hello ", st.value);
        assertEquals(6, st.caretPos);

        // Home 移至索引 0；Delete 删掉 'h'；输入 'H' 在句首插入 -> 得到 "Hello "
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_HOME, false, 64);
        assertEquals(0, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_DELETE, false, 64);
        assertEquals("ello ", st.value);
        assertEquals(0, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, 'H', 0, false, 64);
        assertEquals("Hello ", st.value);
        assertEquals(1, st.caretPos);

        // End 移至索引 6；粘贴多行文本 -> 自动清洗换行符并遵守最大长度 maxLen 截断
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_END, false, 64);
        assertEquals(6, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyPaste(st, "GTNH\r\n2.9", 14);
        assertEquals("Hello GTNH 2.9", st.value);
        assertEquals(14, st.caretPos);

        // 左移 4 次 -> 光标停在 " 2.9" 前（索引 10）；Backspace 删掉 'H'（索引 9），Delete 删掉空格（索引 9）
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

        // Ctrl+Left 跳至单词 "GTN2" 词首，Ctrl+Right 跳过整个单词至词尾
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_LEFT, true, 64);
        assertEquals(6, st.caretPos);
        st = LiquidWidgets.TextEditPolicy.applyKey(st, '\0', LiquidWidgets.TextEditPolicy.KEY_RIGHT, true, 64);
        assertEquals(10, st.caretPos);

        // Linux/Windows 下 Ctrl+Backspace 产生的 ASCII 127 DEL 控制字符同样触发整词删除
        st = LiquidWidgets.TextEditPolicy.applyKey(st, (char) 127, 0, false, 64);
        assertEquals("Hello .9", st.value);

        // 2. 实时 LiquidWidgets 输入框交互：右键一键清空、点击末尾 'x' 按钮清空与文本中间插入输入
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

        // 在输入框内点击鼠标右键（button == 1）立即清空内容并自动获取焦点！
        assertTrue(ui.handleMouseClicked(140, 65, 1));
        assertEquals("search_box", ui.getFocusedInputId());
        assertEquals("", input.value);
        assertEquals(0, input.caretPos);
        assertEquals(1, changeCount[0]);

        // 先输入 "AC"，左移一格光标，再输入 "B" -> 得到 "ABC"
        assertTrue(ui.handleKeyTyped('A', 0, false));
        assertTrue(ui.handleKeyTyped('C', 0, false));
        assertTrue(ui.handleKeyTyped('\0', LiquidWidgets.TextEditPolicy.KEY_LEFT, false));
        assertEquals(1, input.caretPos);
        assertTrue(ui.handleKeyTyped('B', 0, false));
        assertEquals("ABC", input.value);
        assertEquals(2, input.caretPos);

        // 左键点击（button == 0）输入框右侧末尾 'x' 清空热区 [x+w-24 .. x+w) 立即清空文本！
        input.clearButtonVisible = true;
        assertTrue(ui.handleMouseClicked(290, 65, 0));
        assertEquals("", input.value);
        assertEquals(0, input.caretPos);

        // 延迟渲染悬浮提示框的生命周期校验
        ui.deferTooltip("打开设置", 120, 40);
        assertEquals("打开设置", ui.getDeferredTooltipText());
        ui.beginModalLayer();
        assertNull(ui.getDeferredTooltipText(), "Opening modal layer must clear underlying deferred tooltips");

        // 3. 滚动条数学模型 ScrollBarMath 与滑块拖拽 + 轨道点击实时跳转
        assertEquals(20.0, LiquidWidgets.ScrollBarMath.computeThumbHeight(200, 10, 100), 1.0E-4);
        assertEquals(18.0, LiquidWidgets.ScrollBarMath.computeThumbHeight(100, 1, 500), 1.0E-4,
                "Scrollbar thumb height must never shrink below 18px");
        assertEquals(50.0, LiquidWidgets.ScrollBarMath.computeThumbY(50, 200, 0, 10, 100), 1.0E-4);
        assertEquals(230.0, LiquidWidgets.ScrollBarMath.computeThumbY(50, 200, 90, 10, 100), 1.0E-4);

        ui.beginFrame();
        int curScroll = ui.registerScrollRegion("catalog_list", 20, 50, 300, 200, 100, 10); // maxScroll = 90
        assertEquals(0, curScroll);
        ui.registerScrollBarHeadless("catalog_list", 315, 50, 200, curScroll, 10, 100);

        // 按住滑块顶部附近（y=55，抓取偏移 5）向下拖动一半行程（行程 180 -> y=145 => 比例 0.5 => 滚动值 45）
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
        // 单列与双列布局下的视觉总行数换算
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(0, 2));
        assertEquals(10, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(10, 1));
        assertEquals(5, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(10, 2));
        assertEquals(6, RtsPlannerLinePanel.ScrollMath.computeTotalVisualRows(11, 2));

        // 双列最大滚动行：10 个条目排 2 列 = 5 个视觉行；可视 3 行时 -> maxScroll = 2（绝非 7！）
        assertEquals(2, RtsPlannerLinePanel.ScrollMath.computeMaxScroll(10, 2, 3));
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.computeMaxScroll(6, 2, 3));
        assertEquals(2, RtsPlannerLinePanel.ScrollMath.clampScrollOffset(99, 10, 2, 3));
        assertEquals(0, RtsPlannerLinePanel.ScrollMath.clampScrollOffset(-5, 10, 2, 3));

        // 当存在垂直滚动（maxRowScroll > 0）时，内嵌列宽自动扣除 (scrollbarW + 4)，防止右列卡片压住滚动条
        int wNoScroll = RtsPlannerLinePanel.ScrollMath.computeEmbeddedColWidth(400, 2, 0, 5);
        int wWithScroll = RtsPlannerLinePanel.ScrollMath.computeEmbeddedColWidth(400, 2, 3, 5);
        assertTrue(wWithScroll < wNoScroll, "Scrollable 2-col grid must reserve right scrollbar gutter");
        assertEquals((400 - 4 - 4) / 2, wNoScroll);
        assertEquals((400 - 2 - 9 - 4) / 2, wWithScroll);
    }

    @Test
    void liquidGlassDonutHashAndScissorClipOverflowSymmetryHold() {
        // 1. 基于原生 64 位 FNV-1a 哈希的圆环进度条缓存键敏感度与确定性校验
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
        // 负数分段数安全截断归零
        assertEquals(
                LiquidGlassRenderer.computeDonutHash(96, 12, 0x22FFFFFF, new int[] { 0, 5 }, new int[] { 1, 2 }),
                LiquidGlassRenderer.computeDonutHash(96, 12, 0x22FFFFFF, new int[] { -7, 5 }, new int[] { 1, 2 }));

        // 2. 裁剪栈 pushClipRectPure / popClipRectPure 的交集计算与超过 32 层溢出时的压栈/弹栈对称性
        LiquidGlassRenderer.resetFrameState();
        assertEquals(0, LiquidGlassRenderer.getClipDepth());

        // 外层裁剪框：1920x1080 屏幕 2 倍缩放下的 [100, 50, 400, 300] -> 物理像素 [200, 1080-700=380, 800, 600]
        int[] outer = LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 100, 50, 400, 300);
        assertArrayEquals(new int[] { 200, 380, 800, 600 }, outer);
        assertEquals(1, LiquidGlassRenderer.getClipDepth());

        // 部分超出父容器的嵌套子裁剪框 -> 严格与父级边界求交集截断
        int[] inner = LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 50, 100, 200, 100);
        // 子级原始物理区域：x=[100..500], y=[680..880]；求交后限制为 x=[200..500], y=[680..880]
        assertArrayEquals(new int[] { 200, 680, 300, 200 }, inner);
        assertEquals(2, LiquidGlassRenderer.getClipDepth());

        // 继续压入 38 层嵌套裁剪框（总深度 = 40 > 固定栈容量 CLIP_STACK.length 32！）
        for (int i = 0; i < 38; i++) {
            LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 120, 110, 100, 80);
        }
        assertEquals(40, LiquidGlassRenderer.getClipDepth(),
                "Overflow pushes beyond 32 must still increment clipDepth so popClip stays 1:1 symmetric");

        // 连续弹出 39 次：在退回深度 1 的全过程中，裁剪状态必须始终保持非 null 激活状态！
        for (int expectedRem = 39; expectedRem >= 1; expectedRem--) {
            int[] restored = LiquidGlassRenderer.popClipRectPure();
            assertNotNull(restored, "Scissor must remain active at remaining depth=" + expectedRem);
            assertEquals(expectedRem, LiquidGlassRenderer.getClipDepth());
        }
        assertArrayEquals(new int[] { 200, 380, 800, 600 },
                LiquidGlassRenderer.pushClipRectPure(1920, 1080, 2.0, 0, 0, 960, 540));
        assertNotNull(LiquidGlassRenderer.popClipRectPure()); // 已退回至深度 1
        // 最后一次弹出彻底清空裁剪栈 -> 返回 null 且深度归零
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

        // 将持久化配置重新加载到全新隔离实例后，版本号必须高于初始值 1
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

        // 1. NEI 搜索框/数量框聚焦时按 Esc 仅取消 NEI 焦点而不关闭指挥官界面；在 NEI 打字时按 'E' 绝不误关界面！
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.UNFOCUS_NEI_TEXT,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(esc, keyE, true, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.BLOCK_CLOSE_WHILE_TYPING,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyE, keyE, true, false, false, false));
        assertEquals(NeiBridge.KeyRoutingPolicy.KeyAction.DELEGATE,
                NeiBridge.KeyRoutingPolicy.resolveCommanderKey(keyR, keyE, true, false, false, false));

        // 2. 按 Esc 优先关闭当前打开的弹窗；无弹窗空闲时按 Esc 或 E 均触发灵动岛平滑收起动画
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

        // 折叠 "0/0" 分支后隐藏其下属的库存线材与缺失树脂节点，仅保留 [根节点, 电路板分支(已折叠), 正常兄弟节点]
        Set<String> collapsed = new HashSet<>(Collections.singletonList("0/0"));
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> collapsedFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(root, collapsed, false);
        assertEquals(3, collapsedFlat.size());
        assertTrue(collapsedFlat.get(1).collapsed);

        // 开启“仅看缺料”（missingOnly=true）后剪除已齐备分支，仅保留缺料路径 [根节点 -> 电路板分支 -> 缺失树脂]
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> missingFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(root, Collections.<String>emptySet(), true);
        assertEquals(3, missingFlat.size());
        assertSame(root, missingFlat.get(0).node);
        assertSame(boardBranch, missingFlat.get(1).node);
        assertSame(missingResin, missingFlat.get(2).node);

        // 无任何缺料节点的配方树在 missingOnly=true 下干净折叠为仅剩 [根节点]（size == 1）
        RecipeTreeNode allReadyRoot = new RecipeTreeNode(circuit, 1, 0, 1, null, null, 1, false, false, "就绪",
                Collections.singletonList(okSibling));
        List<LiquidCommanderScreen.TreeFilterPolicy.FlatNode> readyMissingFlat =
                LiquidCommanderScreen.TreeFilterPolicy.flattenTree(allReadyRoot, Collections.<String>emptySet(), true);
        assertEquals(1, readyMissingFlat.size());
        assertFalse(readyMissingFlat.get(0).expandable);

        // 4. 全局搜索策略 GlobalSearchPolicy 支持跨控制台路由的中英文关键词检索
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("ORESIM", "矿脉与油田雷达", "seed"));
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("STORAGE", "站点与箱子名单", "ae2"));
        assertTrue(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("SPECIAL", "农业 · 养蜂 · TC4", "crops"));
        assertFalse(LiquidCommanderScreen.GlobalSearchPolicy.matchesRoute("HOME", "基地总览与工作流", "unrelated_xyz"));

        // 5. 灵动岛帧率无关指数平滑插值与 140ms 通知淡入淡出曲线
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
        // 1. en_US.lang 与 zh_CN.lang 语言键严格一对一对齐校验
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

        // 2. 关键 60fps 帧率守卫：StorageUiApi 仅调用轻量可读容器计数接口，严禁每帧克隆全量库存快照
        String storageUiSrc = readUtf8("src/main/java/com/gtnhrts/api/ui/StorageUiApi.java");
        assertTrue(storageUiSrc.contains("getReadableStorageCount()"),
                "StorageUiApi must query O(N) getReadableStorageCount()");
        assertFalse(storageUiSrc.contains("getStorageContentsSnapshot()"),
                "StorageUiApi must NEVER deep-clone getStorageContentsSnapshot() on UI render path");

        // 3. 分帧预热和主动盘点共用区块内的方块扫描，不能只登记带 TileEntity 的机器。
        String stationRegSrc = readUtf8("src/main/java/com/gtnhrts/world/StationRegistry.java");
        assertEquals(2, stationRegSrc.lines().filter(line -> line.contains("scanColumn(world, feet,")).count(),
                "Both scans must cover crafting tables and water sources in the selected chunks");
        assertTrue(stationRegSrc.contains("getAvailableStockReadOnly("));
        assertTrue(stationRegSrc.contains("StorageAccessConfig.get().getRevision()"));

        String scaleFrameSrc = readUtf8("src/main/java/com/gtnhrts/ui/glass/UiScaleFrame.java");
        assertTrue(scaleFrameSrc.contains("GL11.glPushAttrib("));
        assertTrue(scaleFrameSrc.contains("GL11.GL_DEPTH_BUFFER_BIT"));
        assertTrue(scaleFrameSrc.contains("GL11.GL_COLOR_BUFFER_BIT"));
        assertTrue(scaleFrameSrc.contains("GL11.glPopAttrib()"));
        assertTrue(scaleFrameSrc.contains("getDepth()"));

        String dockSrc = readUtf8("src/main/java/com/gtnhrts/ui/planner/UnifiedCommandDock.java");
        assertTrue(dockSrc.contains("getEffectiveDeviceCount()"),
                "The dock should count devices without listing every natural water source");

        String commanderSrc = readUtf8("src/main/java/com/gtnhrts/ui/screen/LiquidCommanderScreen.java");
        assertTrue(commanderSrc.contains("NeiBridge.KeyRoutingPolicy.resolveCommanderKey("));
        assertTrue(commanderSrc.contains("NeiBridge.clearNeiTextFocus()"));
        assertTrue(commanderSrc.contains("requestAnimatedClose()"));
        assertTrue(commanderSrc.contains("RtsUiApi.get().getModVersion()"));
    }

    @Test
    void imeFocusBridgeDeduplicatesSdlPhysicalCharsAndSupportsChineseCommit() {
        // 1. lwjgl3ify 3.x 开启 SDL_StartTextInput 时的物理按键重复字符去重策略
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

        // 2. 适配键码归一化与 lwjgl3ify 3.0.x (textInputDepth) / 3.1+ (isTextInputActive) 输入法状态探测
        assertEquals(0, ImeFocusBridge.normalizePhysicalKeyCode(0));
        assertEquals(30, ImeFocusBridge.normalizePhysicalKeyCode(30));
        assertEquals(0, ImeFocusBridge.normalizePhysicalKeyCode('中' + 256));
        assertTrue(ImeFocusBridge.resolveTextInputActive(Boolean.TRUE, null), "lwjgl3ify 3.1+ active method");
        assertFalse(ImeFocusBridge.resolveTextInputActive(Boolean.FALSE, 2), "Explicit method result takes precedence");
        assertTrue(ImeFocusBridge.resolveTextInputActive(null, 1), "GTNH 2.9.0 lwjgl3ify 3.0.x textInputDepth>0 fallback");
        assertFalse(ImeFocusBridge.resolveTextInputActive(null, 0), "GTNH 2.9.0 lwjgl3ify 3.0.x textInputDepth==0 inactive");
        assertFalse(ImeFocusBridge.resolveTextInputActive(null, null), "Legacy LWJGL2 / headless fallback inactive");

        // 3. SDL3 中文输入法激活状态下的 LiquidWidgets 端到端打字模拟：
        //    physical 'a'(30) + SDL 'a'(0) + IME '高'(0) + IME '炉'(0) + physical 'b'(48) + SDL 'b'(0) -> "a高炉b"
        LiquidWidgets ui = new LiquidWidgets();
        ui.beginFrame();
        LiquidWidgets.TextInput search = ui.registerInput("global_search", "", "搜索...", 48);
        search.lastX = 20; search.lastY = 20; search.lastW = 240; search.lastH = 30;
        search.visibleThisFrame = true;
        assertTrue(ui.handleMouseClicked(40, 35, 0));
        assertEquals("global_search", ui.getFocusedInputId());

        assertTrue(ui.handleKeyTyped('a', 30, false, true)); // 物理按键事件 -> 被拦截消费并跳过，防止双倍字母
        assertTrue(ui.handleKeyTyped('a', 0, false, true));  // SDL 文本事件 -> 精确插入一次
        assertTrue(ui.handleKeyTyped('高', 0, false, true)); // 中文输入法候选词上屏 -> 正常插入汉字
        assertTrue(ui.handleKeyTyped('炉', 0, false, true)); // 中文输入法继续上屏 -> 正常插入汉字
        assertTrue(ui.handleKeyTyped('b', 48, false, true)); // 物理按键事件 -> 被拦截消费并跳过
        assertTrue(ui.handleKeyTyped('b', 0, false, true));  // SDL 文本事件 -> 精确插入一次
        assertEquals("a高炉b", search.value, "SDL3 IME must insert Chinese cleanly without doubling ASCII");

        // SDL3 输入法激活期间，退格键 Backspace 与全选 Ctrl+A 依然正常工作
        assertTrue(ui.handleKeyTyped('\b', LiquidWidgets.TextEditPolicy.KEY_BACK, false, true));
        assertEquals("a高炉", search.value);
        assertTrue(ui.handleKeyTyped((char) 1, LiquidWidgets.TextEditPolicy.KEY_A, true, true));
        assertTrue(search.allSelected);
        assertTrue(ui.handleKeyTyped('铁', 0, false, true));
        assertEquals("铁", search.value);

        // 调用 releaseImeFocus 干净释放输入焦点并关闭 IME
        ui.releaseImeFocus();
        assertNull(ui.getFocusedInputId());

        // 4. 数量选择器与密码输入框强制禁用 IME，防止纯数字或密钥输入被中文输入法劫持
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
