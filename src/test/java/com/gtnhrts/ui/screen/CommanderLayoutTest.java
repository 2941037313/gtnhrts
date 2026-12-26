package com.gtnhrts.ui.screen;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CommanderLayoutTest {
    @Test
    void switchingLayoutMovesPatternsAndQueueWithoutCoveringContent() {
        var pages = LiquidCommanderScreen.Route.PRIMARY;
        assertEquals(java.util.List.of("总览", "库存", "合成", "工作区", "工具"),
                pages.stream().map(page -> page.label).toList());
        assertEquals(java.util.List.of("Overview", "Inventory", "Craft queue", "Workspace", "Tools"),
                LiquidCommanderScreen.Route.COMBINED.stream().map(page -> page.labelEn).toList());
        var terminal = LiquidCommanderScreen.Route.INVENTORY;
        var patterns = LiquidCommanderScreen.Route.CRAFTING;
        var queue = LiquidCommanderScreen.Route.QUEUE;
        assertEquals(patterns, queue.tab(false));
        assertEquals(patterns, patterns.tab(false));
        assertEquals(terminal, patterns.tab(true));
        assertEquals(queue, queue.tab(true));
        for (int width : new int[]{320, 560, 640, 735, 736, 868, 1140, 1180}) {
            for (int height : new int[]{240, 480, 654, 720}) {
                var window = new CommanderBounds(0, 0, width, height);
                var header = window.top(window.headerHeight()).inset(window.pad(), 0);
                var content = window.below(window.headerHeight()).inset(window.pad());
                assertTrue(header.bottom() <= content.y());
                assertTrue(content.right() < width && content.bottom() < height);
                var nav = header.before(6 * (Math.min(34, width / 14) + Math.max(1, window.pad() / 3)) + window.pad());
                assertTrue(nav.w() / pages.size() >= 30);
                for (int index = 1; index < pages.size(); index++)
                    assertTrue(nav.cell(index - 1, pages.size(), 0).right() <= nav.cell(index, pages.size(), 0).x());
            }
        }
    }

    @Test
    void searchResultsAndBlankSpaceBlockUnderlyingButtonsAndScrolling() {
        LiquidWidgets widgets = new LiquidWidgets();
        AtomicInteger taps = new AtomicInteger();
        widgets.beginFrame();
        widgets.addHit(0, 0, 360, 240, () -> taps.addAndGet(10), () -> taps.addAndGet(100));
        widgets.registerScrollRegion("inventory", 0, 0, 360, 240, 50, 8);
        widgets.deferTooltip("underneath", 32, 32);
        widgets.beginSearchOverlay(24, 24, 240, 180, 32, 32);
        widgets.addHit(32, 32, 200, 32, taps::incrementAndGet);
        assertNull(widgets.getDeferredTooltipText());
        assertTrue(widgets.handleMouseClicked(44, 44, 0));
        assertTrue(widgets.handleMouseClicked(44, 44, 1));
        assertTrue(widgets.handleMouseClicked(26, 132, 0));
        assertTrue(widgets.handleMouseWheel(44, 44, -120, false));
        assertEquals(0, widgets.getScrollOffset("inventory"));
        assertEquals(1, taps.get());
        assertTrue(widgets.handleMouseClicked(290, 132, 0));
        assertEquals(11, taps.get());
        widgets.beginFrame();
        assertFalse(widgets.isOverSearchOverlay(44, 44));
    }

    @Test
    void nativeNeiDockedBoundsStayCenteredAndKeepTopBottomAndSideClearance() {
        int[][] viewports = {
                // {vw, vh, mcW, mcH}
                {1280, 720, 960, 540},   // 1080p GUI Scale 2
                {1280, 720, 640, 360},   // 1080p GUI Scale 3
                {1280, 720, 480, 270},   // 1080p GUI Scale 4
                {1280, 720, 640, 360},   // 720p GUI Scale 2
                {1280, 720, 427, 240},   // 720p GUI Scale 3
                {1280, 720, 853, 480},   // 1440p GUI Scale 3
                {1707, 720, 853, 360},   // 2560x1080 ultrawide GUI Scale 3
                {1280, 720, 427, 240}    // 854x480 GUI Scale 2
        };
        for (int[] vp : viewports) {
            int vw = vp[0], vh = vp[1], mcW = vp[2], mcH = vp[3];
            CommanderLayout.ShellBounds b = CommanderLayout.computeShellBounds(
                    vw, vh, mcW, mcH, true, CommanderLayout.DEFAULT_WIDTH_PERCENT, 1.0);

            // Horizontally centered for symmetric NEI left bookmark & right item panels
            assertEquals((mcW - b.xSize()) / 2, b.guiLeft(),
                    "guiLeft must be horizontally centered for NEI at mcW=" + mcW);
            int leftSide = b.guiLeft();
            int rightSide = mcW - (b.guiLeft() + b.xSize());
            assertTrue(Math.abs(leftSide - rightSide) <= 1,
                    "Left/right NEI side margins must be symmetric: " + leftSide + " vs " + rightSide);
            assertTrue(leftSide >= CommanderLayout.NEI_MIN_SIDE_MC,
                    "Minimum side space for native NEI must be preserved: " + leftSide);

            // Top & bottom clearance for NEI subset dropdown, utility bar, and centered search bar (mcH - ySize > 40)
            assertTrue(b.guiTop() >= 22, "Top clearance must clear NEI top bar: " + b.guiTop());
            assertTrue(mcH - (b.guiTop() + b.ySize()) >= 22, "Bottom clearance must clear NEI bottom bar");
            assertTrue(mcH - b.ySize() > 40,
                    "mcH - ySize must exceed NEI's 40px threshold so centered search bar stays visible");
        }
    }

    @Test
    void wideningCommanderWindowShrinksNativeNeiSidesProportionallyAndViceVersa() {
        CommanderLayout.ShellBounds narrow = CommanderLayout.computeShellBounds(1280, 720, 640, 360, true, 48, 1.0);
        CommanderLayout.ShellBounds medium = CommanderLayout.computeShellBounds(1280, 720, 640, 360, true, 66, 1.0);
        CommanderLayout.ShellBounds wide = CommanderLayout.computeShellBounds(1280, 720, 640, 360, true, 84, 1.0);

        assertTrue(narrow.xSize() < medium.xSize() && medium.xSize() < wide.xSize());
        assertTrue(narrow.shellW() < medium.shellW() && medium.shellW() < wide.shellW());
        // Narrower center leaves larger NEI side width; wider center shrinks NEI side width smoothly
        assertTrue(narrow.guiLeft() > medium.guiLeft() && medium.guiLeft() > wide.guiLeft());
        assertTrue(wide.guiLeft() >= CommanderLayout.NEI_MIN_SIDE_MC);

        // Symmetric edge dragging on left and right edges yields identical width percentages
        assertEquals(CommanderLayout.widthPercentFromEdgeDrag(1280, 220),
                CommanderLayout.widthPercentFromEdgeDrag(1280, 1280 - 220));
        assertEquals(CommanderLayout.MIN_WIDTH_PERCENT, CommanderLayout.widthPercentFromEdgeDrag(1280, 640));
        assertEquals(CommanderLayout.MAX_WIDTH_PERCENT, CommanderLayout.widthPercentFromEdgeDrag(1280, 1280));
    }

    @Test
    void builderViewportAndRectIntersectionSupportNativeNeiAvoidance() {
        CommanderLayout.ShellBounds builder = CommanderLayout.computeBuilderViewport(1280, 720, 640, 360, true, 66);
        assertEquals((640 - builder.xSize()) / 2, builder.guiLeft());
        assertTrue(builder.guiTop() >= 22);
        assertTrue(360 - builder.ySize() > 40);

        assertTrue(CommanderLayout.rectIntersects(100, 50, 18, 18, 108, 40, 200, 180));
        assertFalse(CommanderLayout.rectIntersects(80, 50, 18, 18, 108, 40, 200, 180));
        assertFalse(CommanderLayout.rectIntersects(100, 50, 0, 18, 100, 50, 200, 180));
    }

    @Test
    void nativeNeiControlsArePreservedWithoutWidgetStripping() throws Exception {
        String neiBridge = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/compat/nei/NeiBridge.java")), StandardCharsets.UTF_8);
        assertFalse(neiBridge.contains("stripCommanderWidgets();"),
                "NeiBridge must not strip native NEI buttons or search/pagination widgets");

        String neiHandler = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/compat/nei/RtsNeiGuiHandler.java")), StandardCharsets.UTF_8);
        assertTrue(neiHandler.contains("public boolean hideItemPanelSlot("),
                "RtsNeiGuiHandler must implement hideItemPanelSlot to avoid overlapping center window/modals");
        assertTrue(neiHandler.contains("RtsConfig.uiShowBuilderNeiSidebars")
                        && neiHandler.contains("RtsConfig.uiShowNeiSidebars")
                        && neiHandler.contains("if (!show)"),
                "RtsNeiGuiHandler must independently check Commander/Builder NEI switches and preserve native NEI visibility when enabled");
        assertTrue(com.gtnhrts.RtsConfig.uiShowNeiSidebars,
                "Commander NEI sidebars should be enabled by default");
        assertFalse(com.gtnhrts.RtsConfig.uiShowBuilderNeiSidebars,
                "3D Builder NEI sidebars should be disabled by default");
    }

    @Test
    void allPixelIconSlotsHaveStarterPngAssetsAndBackdropDimmingIsEnabled() throws Exception {
        for (com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon icon : com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.values()) {
            java.nio.file.Path png = Paths.get("src/main/resources", icon.assetPath());
            assertTrue(Files.isRegularFile(png), "Missing starter pixel icon asset: " + png);
            byte[] bytes = Files.readAllBytes(png);
            assertTrue(bytes.length > 32, "Starter PNG should not be empty: " + png);
            // Verify PNG signature
            assertEquals((byte) 0x89, bytes[0]);
            assertEquals((byte) 'P', bytes[1]);
            assertEquals((byte) 'N', bytes[2]);
            assertEquals((byte) 'G', bytes[3]);
        }

        String commanderSrc = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/ui/screen/LiquidCommanderScreen.java")), StandardCharsets.UTF_8);
        assertTrue(commanderSrc.contains("this.drawGradientRect(0, 0, this.width, this.height,"),
                "LiquidCommanderScreen.drawDefaultBackground must darken the world backdrop behind NEI");
        assertTrue(commanderSrc.contains("commander.render(") && commanderSrc.contains("buildNavigation(k,"));
        assertFalse(commanderSrc.contains("renderLeftPixelEarDock("));
        assertFalse(commanderSrc.contains("sidebarVersionBadge("));
    }
}
