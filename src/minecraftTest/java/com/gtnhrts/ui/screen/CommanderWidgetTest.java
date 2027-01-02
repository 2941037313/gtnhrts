package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.MCHelper;
import com.cleanroommc.modularui.api.IThemeApi;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.theme.ThemeManager;
import com.cleanroommc.modularui.utils.AssetHelper;
import com.cleanroommc.modularui.widgets.ListWidget;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.ToggleButton;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.GtCraftToolsTest;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import net.minecraft.client.resources.IResource;
import net.minecraft.util.ResourceLocation;
import com.cleanroommc.modularui.api.widget.Interactable;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.mockito.Mockito;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CommanderWidgetTest {
    private static Stream<IWidget> all(IWidget parent) {
        return Stream.concat(Stream.of(parent), parent.getChildren().stream().flatMap(CommanderWidgetTest::all));
    }

    private static void close(ModularScreen screen) {
        screen.getPanelManager().closeAll();
        screen.getPanelManager().dispose();
    }

    @Test void escapeDiscardsAnEditedItemOrFluidQuantityImmediately() {
        for (var key : List.of(ItemKey.of("minecraft:paper"), ItemKey.fluid("water"))) {
            var ui = new LiquidWidgets();
            var picker = new LiquidOverlays();
            picker.openQuantityPickerHeadless(ui, key, null);
            picker.handleKeyTyped(ui, '7', Keyboard.KEY_7, false, false, null);
            picker.handleKeyTyped(ui, '3', Keyboard.KEY_3, false, false, null);
            assertEquals("73", picker.getQuantityInputValue());
            picker.handleKeyTyped(ui, '\0', Keyboard.KEY_ESCAPE, false, false, null);
            assertFalse(picker.isOpen());
            assertFalse(picker.isQuantityPickerOpen());
            assertNull(ui.getFocusedInputId());
            picker.openQuantityPickerHeadless(ui, key, null);
            assertNotEquals("73", picker.getQuantityInputValue());
            picker.handleKeyTyped(ui, '\0', Keyboard.KEY_ESCAPE, false, false, null);
            assertFalse(picker.isOpen());
        }
    }

    @Test void actualThemeLoaderReadsBothJsonPalettes() {
        try (var assets = Mockito.mockStatic(AssetHelper.class)) {
            var index = resource("themes.json");
            assets.when(() -> AssetHelper.findAssets("themes.json")).thenReturn(List.of(index));
            assets.when(() -> AssetHelper.findAsset(Mockito.any(ResourceLocation.class))).thenAnswer(call -> {
                ResourceLocation location = call.getArgument(0);
                if (!"gtnhrts".equals(location.getResourceDomain())) return null;
                return resource(location.getResourcePath());
            });
            ThemeManager.reload();
            // A palette's luminance alone cannot select between the two dark materials.
            var colors = new java.util.HashSet<Integer>();
            for (var def : com.gtnhrts.ui.theme.RtsTheme.all()) {
                var theme = IThemeApi.get().getTheme(def.modularId());
                assertEquals(def.modularId(), theme.getId());
                var palette = def.base;
                assertTrue(colors.add(palette.bg), def.id);
                var panel = theme.getPanelTheme().getTheme();
                var button = theme.getButtonTheme().getTheme();
                var hover = theme.getButtonTheme().getHoverTheme();
                assertEquals(palette.bg, panel.getColor());
                assertEquals(palette.ink, panel.getTextColor());
                assertEquals(palette.muted, panel.getIconColor());
                assertEquals(palette.surface, button.getColor());
                assertEquals(palette.hover, hover.getColor());
                assertEquals(palette.accent, button.getIconColor());
                assertEquals(palette.accentHover, hover.getIconColor());
                assertEquals(palette.input, theme.getTextFieldTheme().getTheme().getColor());
                assertEquals(palette.nav, theme.getToggleButtonTheme().getTheme().getColor());
                assertEquals(palette.border, theme.getScrollbarTheme().getTheme().getColor());
            }
        }
    }

    @Test void bundledIconsHaveTheirIntendedBoundsAndTransparency() throws Exception {
        for (var badge : com.gtnhrts.ui.glass.RtsBadges.Badge.values()) {
            image("badge/" + badge.fileName, badge.nativeWidth, badge.nativeHeight);
        }
        for (String icon : List.of("nav_home", "nav_crafting", "hdr_search", "ctrl_settings", "act_queue"))
            image("pixel_icons/" + icon, 16, 16);
        for (String tool : List.of("world", "blueprints", "ai", "special", "tinkers", "oresim"))
            image("pixel_icons/nav_" + tool, 64, 64);
        for (String section : List.of("queue", "lines", "patterns", "search"))
            image("pixel_icons/empty_" + section, 144, 96);
        image("pixel_icons/nei_order", 16, 16);
        image("pixel_icons/nei_select", 10, 8);
    }

    private static void image(String name, int width, int height) throws java.io.IOException {
        try (var stream = CommanderWidgetTest.class.getResourceAsStream("/assets/gtnhrts/textures/gui/" + name + ".png")) {
            assertNotNull(stream, name);
            var image = javax.imageio.ImageIO.read(stream);
            assertNotNull(image, name);
            assertEquals(width, image.getWidth(), name);
            assertEquals(height, image.getHeight(), name);
            var pixels = image.getRGB(0, 0, width, height, null, 0, width);
            assertTrue(java.util.Arrays.stream(pixels).anyMatch(p -> p >>> 24 == 0), name);
            assertTrue(java.util.Arrays.stream(pixels).anyMatch(p -> p >>> 24 > 200), name);
        }
    }

    private static IResource resource(String name) {
        var file = Mockito.mock(IResource.class);
        Mockito.when(file.getInputStream()).thenAnswer(call -> {
            var stream = CommanderWidgetTest.class.getResourceAsStream("/assets/gtnhrts/" + name);
            assertNotNull(stream, name);
            return stream;
        });
        return file;
    }

    @Test void inventoryGridFitsCompactColumnsAndPreservesScrollLimitWithFiftyThousandItems() {
        var bounds = new CommanderBounds(83, 25, 672, 520);
        var rows = Collections.nCopies(50000, new TerminalCatalog.Row(ItemKey.of("test:ingot", 0, "铁锭"), 64, false));
        var layout = InventoryLayout.fit(bounds.local().below(bounds.headerHeight()).inset(bounds.pad()));
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 850, 580, "gtnhrts.dark", k ->
                k.root.child(new InventoryGrid(k, layout, () -> rows, 0, key -> null, item -> {}, (item,button) -> {})));
        try {
            var grid = (InventoryGrid) screen.getMainPanel().getChildren().get(0);
            assertTrue(layout.columns() > 9);
            assertEquals((layout.visibleRows() + 1) * layout.columns(), grid.getChildren().size());
            assertEquals(bounds.x() + layout.grid().x(), grid.getArea().x);
            assertEquals(layout.cellWidth(), grid.getChildren().get(1).getArea().x - grid.getChildren().get(0).getArea().x);
            assertEquals(layout.rowPitch(), grid.getChildren().get(layout.columns()).getArea().y - grid.getChildren().get(0).getArea().y);
            grid.syncPosition(layout.rowPitch() * 3 + 4);
            assertEquals(4, grid.getScrollY());
            grid.syncPosition(Integer.MAX_VALUE);
            assertEquals(layout.scrollLimit(rows.size()), grid.offset());
            grid.syncPosition(-1);
            assertEquals(0, grid.offset());
        } finally { close(screen); }
    }

    @Test void columnDragKeepsItsPointerAnchorAcrossRemountsAndSavesOnlyOnRelease() {
        var window = new CommanderBounds(191, 38, 846, 656);
        var handles = new TerminalDividers();
        int oldSplit = RtsConfig.uiTerminalSplit;
        boolean oldLock = RtsConfig.uiLayoutLocked;
        try (var config = Mockito.mockStatic(RtsConfig.class)) {
            RtsConfig.uiLayoutLocked = false;
            RtsConfig.uiTerminalSplit = 500;
            var first = CraftingLayout.fit(window.body());
            var grip = first.divider().move(window.x(), window.y());
            int x = grip.x() + 1;
            int y = grip.cy();
            for (int offset : new int[]{0, -20, -44, 15, 60}) {
                var split = CraftingLayout.fit(window.body(), RtsConfig.uiTerminalSplit, false);
                var panel = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), window, 1280, 720, "gtnhrts.dark",
                        k -> { handles.begin(); handles.columns(k, split); });
                try {
                    if (offset == 0) {
                        assertFalse(handles.press(first.divider().cx(), first.divider().cy(), 1000));
                        assertTrue(handles.press(x, y, 1000));
                    }
                    handles.drag(x + offset, y + 12);
                    assertTrue(handles.dragging());
                    var current = CraftingLayout.fit(window.body(), RtsConfig.uiTerminalSplit, false);
                    assertEquals(first.inventory().w() + offset, current.inventory().w());
                    config.verify(RtsConfig::save, Mockito.never());
                } finally { close(panel); }
            }
            assertTrue(handles.finish());
            assertFalse(handles.finish());
            config.verify(RtsConfig::save, Mockito.times(1));
            RtsConfig.uiLayoutLocked = true;
            assertFalse(handles.press(x + 15, y, 2000));
        } finally {
            RtsConfig.uiTerminalSplit = oldSplit;
            RtsConfig.uiLayoutLocked = oldLock;
        }
    }

    @Test void layoutLockAlsoPreventsDraggingTheSettingsWidthSlider() {
        boolean before = RtsConfig.uiLayoutLocked;
        try {
            RtsConfig.uiLayoutLocked = true;
            var bounds = CommanderSettings.bounds(520, 370);
            var panel = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 520, 370, "gtnhrts.dark",
                    k -> new CommanderSettings().build(k, ignored -> {}, () -> {}));
            try {
                assertTrue(all(panel.getMainPanel()).noneMatch(SliderWidget.class::isInstance));
                assertEquals(4, all(panel.getMainPanel()).filter(ToggleButton.class::isInstance).count());
            } finally { close(panel); }
        } finally {
            RtsConfig.uiLayoutLocked = before;
        }
    }

    @Test void settingsUseRealSliderAndToggleWidgetsInAScrollablePanel() {
        var state = new CommanderSettings();
        var b = CommanderSettings.bounds(400, 211);
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), b, 400, 211, "gtnhrts.light",
                k -> state.build(k, ignored -> {}, () -> {}));
        try {
            var controls = all(screen.getMainPanel()).toList();
            assertEquals(4, controls.stream().filter(ToggleButton.class::isInstance).count());
            assertEquals(1, controls.stream().filter(SliderWidget.class::isInstance).count());
            var list = (ListWidget<?,?>) controls.stream().filter(ListWidget.class::isInstance)
                    .max(java.util.Comparator.comparingInt(w -> w.getArea().width)).orElseThrow();
            var data = list.getScrollData();
            data.scrollTo(list.getScrollArea(), 100000);
            assertEquals(Math.max(0, data.getScrollSize() - list.getArea().height), data.getScroll());
            data.scrollTo(list.getScrollArea(), -100);
            assertEquals(0, data.getScroll());
        } finally { close(screen); }
    }

    private static void click(ModularScreen screen, int x, int y) {
        screen.getContext().updateState(x, y, 0);
        screen.onFrameUpdate();
        screen.onMousePressed(0);
        screen.onMouseRelease(0);
    }

    @Test void toolPickerUsesMaterialTilesAndCancelDoesNotRunAfterConfirmation() {
        var role = GtCraftTools.Role.HARD_HAMMER;
        var options = ToolMaterialPicker.options(role, List.of(GtCraftToolsTest.IRON_TOOL, GtCraftToolsTest.BRONZE_TOOL),
                java.util.Map.of());
        var bounds = CommanderSettings.bounds(396, 214);
        for (var theme : List.of("gtnhrts.classic", "gtnhrts.light", "gtnhrts.dark")) {
            var calls = new java.util.ArrayList<String>();
            var state = new CommanderSettings();
            var picker = new ToolMaterialPicker(role, true, calls::add, options);
            state.openPicker(picker);
            var initial = state.view();
            var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 396, 214, theme,
                    k -> state.build(k, message -> fail(message), state::closePicker));
            try (var loader = Mockito.mockStatic(Loader.class);
                 var player = Mockito.mockStatic(MCHelper.class);
                 var clock = Mockito.mockStatic(Minecraft.class);
                 var sound = Mockito.mockStatic(Interactable.class)) {
                var grid = all(screen.getMainPanel()).filter(VirtualGrid.class::isInstance).findFirst().orElseThrow();
                var second = grid.getChildren().get(1).getArea();
                assertEquals(grid.getChildren().get(0).getArea().y, second.y);
                var tile = (com.cleanroommc.modularui.widget.Widget<?>) grid.getChildren().get(1);
                try (var draw = Mockito.mockStatic(CommanderWidgets.class)) {
                    tile.getBackground().draw(screen.getContext(), 0, 0, second.width, second.height, null);
                }
                click(screen, second.x + 65, second.y + 16);
                assertTrue(calls.isEmpty(), "Choosing a tile must not immediately resume the job");
                assertEquals("Bronze", picker.selection());
                assertNotEquals(initial, state.view(), "Rebuild the confirm button after selection");
                assertTrue(picker.applySelection());
                state.closePicker();
                assertEquals(List.of("Bronze"), calls);
            } finally { close(screen); }
        }
    }

    @Test void patternBadgeDoesNotReplaceTheItemOrFluidDisplayInSingleChildButtons() {
        var bounds = new CommanderBounds(50, 30, 462, 360);
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 880, 600,
                "gtnhrts.dark", k -> k.root.child(VirtualGrid.items(k, k.body, List.of("paused"),
                        new VirtualGrid.Position(), 34, 34, 30, 2, 2, (icon, saved) -> {},
                        (saved, w, h, over) -> {}, (saved, w, h, over) -> {}, (saved, button) -> {})));
        try {
            var grid = screen.getMainPanel().getChildren().get(0);
            var button = grid.getChildren().get(0);
            assertEquals(1, button.getChildren().size());
            var icon = assertInstanceOf(InventoryGrid.CellIcon.class, button.getChildren().get(0));
            var layers = icon.getChildren();
            assertEquals(3, layers.size());
            assertInstanceOf(com.cleanroommc.modularui.widgets.ItemDisplayWidget.class, layers.get(0));
            assertInstanceOf(com.cleanroommc.modularui.widgets.FluidDisplayWidget.class, layers.get(1));
            assertEquals(30, layers.get(2).getArea().width);
        } finally {
            close(screen);
        }
    }

    @Test void orderButtonsAndScrollAreasStaySeparateOnNarrowAndDockedPreviews() {
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class)) {
            for (boolean ready : List.of(true, false)) for (var bounds : List.of(new CommanderBounds(18, 12, 306, 324),
                    new CommanderBounds(682, 75, 352, 474), new CommanderBounds(95, 58, 454, 548),
                    new CommanderBounds(670, 8, 274, 604), new CommanderBounds(670, 8, 264, 394),
                    new CommanderBounds(670, 8, 240, 420))) {
                var dialog = new OrderSheet();
                var item = ItemKey.of("test:part", 0, "部件");
                var events = Mockito.mock(OrderSheet.Events.class);
                var recipe = new RecipeStep("part", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 12,
                        List.of(), List.of(), false, item, 1, List.of());
                var stage = new ProductionPlan.PlannedStage(0, recipe, null, 130, 130, Map.of(), List.of());
                var plan = ready ? ProductionPlan.ok(item, 130, List.of(stage), Map.of(), Map.of(), null) : null;
                var preview = new OrderSheet.Preview(item, 130, "", plan, false, false, "", null, 0, false);
                var fields = new LiquidWidgets();
                var screen = CommanderWindow.mount(new GuiScreen(), fields, bounds, 1180, 640,
                        "gtnhrts.dark", k -> dialog.build(k, preview, null, events));
                try {
                    int start = bounds.x() + bounds.pad(), end = bounds.right() - bounds.pad();
                    int stepY = bounds.y();
                    while (stepY < bounds.bottom() && !dialog.onStepper(start + 12, stepY)) stepY++;
                    assertTrue(stepY > bounds.y() && stepY < bounds.cy());
                    int plus = start + 12;
                    while (plus < end && dialog.onStepper(plus, stepY)) plus++;
                    int middle = (start + plus) / 2;
                    assertTrue(plus - start >= 110, "Leave room for value and both buttons");
                    assertTrue(end - plus >= 104, "Four presets beside the input on every tested width");
                    assertFalse(dialog.onStepper(middle, bounds.bottom() - 16));
                    assertFalse(dialog.acceptsWheel(middle, stepY + 10));
                    assertTrue(dialog.acceptsWheel(start + 12, stepY + 10));
                    assertTrue(dialog.acceptsWheel(plus - 12, stepY + 10));
                    fields.registerInput(OrderSheet.INPUT, "1", "", 12);
                    fields.setFocusedInputId(OrderSheet.INPUT);
                    assertTrue(dialog.acceptsWheel(middle, stepY + 10));
                    assertFalse(dialog.acceptsWheel(middle, stepY + 85));
                    assertFalse(dialog.acceptsWheel(start + 31, stepY + 10));
                    click(screen, start + 14, stepY + 14);
                    click(screen, plus - 14, stepY + 14);
                    for (int i = 0; i < 4; i++) {
                        int x = plus + (2 * i + 1) * (end - plus) / 8;
                        assertFalse(dialog.acceptsWheel(x, stepY + 10));
                        click(screen, x, stepY + 14);
                        Mockito.verify(events).preset(8 << i);
                    }
                    Mockito.verify(events).adjust(-1);
                    Mockito.verify(events).adjust(1);
                    int bodyW = bounds.w() - 2 * bounds.pad();
                    boolean stacked = bodyW < 358;
                    int editOffset = stacked ? 48 : 14;
                    click(screen, bounds.x() + bounds.pad() + 24, bounds.bottom() - bounds.pad() - editOffset);
                    Mockito.verify(events).editPattern();
                    int treeX = bounds.x() + bounds.pad() + (stacked ? bodyW - 24 : bodyW * 3 / 8);
                    click(screen, treeX, bounds.bottom() - bounds.pad() - editOffset);
                    Mockito.verify(events).openTree();
                    Mockito.verify(events, Mockito.never()).enqueue();
                    int queueX = bounds.x() + bounds.pad() + (stacked ? bodyW / 4 : bodyW * 5 / 8);
                    click(screen, queueX, bounds.bottom() - bounds.pad() - 14);
                    Mockito.verify(events).enqueue();
                    Mockito.verify(events, Mockito.never()).submit();
                    // The time and bottleneck should not obstruct the primary control on a confirmed plan.
                    click(screen, bounds.right() - bounds.pad() - 24, bounds.bottom() - bounds.pad() - 14);
                    Mockito.verify(events, Mockito.times(ready ? 1 : 0)).submit();
                    click(screen, bounds.right() - bounds.pad() - 14, bounds.y() + 15);
                    Mockito.verify(events).close();
                } finally { close(screen); }
            }
        }
    }

    @Test void patternEditorQueuesOneItemOrTheTypedAmountWithoutOpeningPreviewOrSaving() {
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class);
             var source = Mockito.mockStatic(InGameRecipeSource.class);
             var stations = Mockito.mockStatic(StationRegistry.class);
             var service = Mockito.mockStatic(CraftingUiApi.class);
             var icons = Mockito.mockStatic(ItemKeyAdapter.class)) {
            var index = Mockito.mock(InGameRecipeSource.class);
            source.when(InGameRecipeSource::get).thenReturn(index);
            Mockito.when(index.isIndexed()).thenReturn(true);
            var storage = Mockito.mock(StationRegistry.class);
            stations.when(StationRegistry::get).thenReturn(storage);
            var api = Mockito.mock(CraftingUiApi.class);
            service.when(CraftingUiApi::get).thenReturn(api);
            var product = ItemKey.of("test:wire");
            var step = new RecipeStep("draw", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 12,
                    List.of(IngredientSpec.consumed(ItemKey.of("test:ingot"), 1)), List.of(), false, product, 4, List.of());
            Mockito.when(api.treeRecipeChoices(product)).thenReturn(new ProductionPlanner.StationChoices(List.of(step), 1));
            var queue = new ProductionQueue();
            Mockito.when(api.enqueueOnly(Mockito.any(), Mockito.eq(false))).thenAnswer(call ->
                    queue.enqueueDraft(call.getArgument(0), false) >= 0);
            var host = Mockito.mock(LiquidCommanderScreen.class);
            var fields = new LiquidWidgets();
            var editor = new PatternEditor(fields, message -> {}, host);
            var pin = PinnedRecipeSpec.encodeIndexedChoice(step);
            editor.load(product, pin);
            var bounds = new CommanderBounds(22, 34, 628, 520);
            var screen = CommanderWindow.mount(new GuiScreen(), fields, bounds, 1180, 640,
                    "gtnhrts.light", k -> editor.build(k, k.body));
            try {
                int x = bounds.right() - bounds.pad() - 42;
                int y = bounds.bottom() - bounds.pad() - 24;
                click(screen, x, y);
                assertEquals(1, queue.size());
                assertEquals(1, queue.getSelectedEntry().getCount(), "one item, even if the recipe outputs four");
                assertTrue(editor.inline());
                var amount = fields.registerInput("pattern_order_amount", "", "", 64);
                amount.value = "37";
                click(screen, x, y);
                assertEquals(2, queue.size());
                assertEquals(37, queue.getSelectedEntry().getCount());
                assertEquals(pin, queue.getSelectedEntry().getPinnedRecipeOverride());
                assertTrue(editor.inline());
                var tree = new ProductionQueue.QueueEntry(product, null, 13, pin);
                var input = ItemKey.of("test:ingot");
                tree.setRoutePin(input, "test:child");
                editor.editTree(tree, pin);
                Mockito.when(api.enqueueOnly(Mockito.any(), Mockito.eq(true))).thenAnswer(call ->
                        queue.enqueueDraft(call.getArgument(0), true) >= 0);
                click(screen, x, y);
                assertEquals(3, queue.size());
                assertEquals(13, queue.getSelectedEntry().getCount());
                assertTrue(queue.getSelectedEntry().hasRoutePin(input));
                Mockito.verify(host, Mockito.never()).openQuantityPicker(Mockito.any(), Mockito.any(), Mockito.any());
                Mockito.verify(api, Mockito.never()).enqueueDraftOrStart(Mockito.any());
            } finally { close(screen); }
        }
    }

    @Test void switchingHistoryOnlyReplacesTheRightColumn() {
        var queue = Mockito.spy(new ProductionQueue());
        var patterns = java.util.stream.IntStream.range(0, 80)
                .mapToObj(i -> new ProductionQueue.Pattern(ItemKey.of("test:part" + i).canonicalKey(),
                        "workbench", false, true, false)).toList();
        Mockito.doReturn(patterns).when(queue).patternChoices();
        for (int i = 0; i < 4; i++) {
            queue.addOrIncrement(ItemKey.of("test:done" + i, 0, "成品" + i), null, 4);
            queue.finishEntry(queue.getEntries().get(0).entryId, ProductionHistory.Result.COMPLETED);
        }
        for (int i = 0; i < 24; i++) queue.addOrIncrement(ItemKey.of("test:order" + i), null, 1);
        try (var production = Mockito.mockStatic(ProductionQueue.class, Mockito.CALLS_REAL_METHODS);
             var stacks = Mockito.mockStatic(ItemKeyAdapter.class);
             var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class)) {
            production.when(ProductionQueue::get).thenReturn(queue);
            var fields = new LiquidWidgets();
            var host = Mockito.mock(LiquidCommanderScreen.class);
            var board = new OrderBoard(host);
            var entries = CraftingUiApi.get().getQueueEntries();
            board.update(entries, null, null);
            var window = new CommanderBounds(60, 24, 846, 660);
            var frame = CommanderFrame.fit(window, true);
            var layout = HomeLayout.fit(frame.body(), false);
            for (int step = 0; step < 4; step++) {
                boolean listOnly = step == 3;
                var screen = CommanderWindow.mount(new GuiScreen(), fields, window, 1180, 720, "gtnhrts.light",
                        k -> board.overview(k.inFrame(frame), listOnly, false, "", () -> {}));
                try {
                    var widgets = screen.getMainPanel().getChildren();
                    var lists = widgets.stream().filter(CommanderWidgets.VirtualRows.class::isInstance)
                            .map(CommanderWidgets.VirtualRows.class::cast).toList();
                    assertEquals(step == 1 ? 2 : 1, lists.size());
                    var orders = lists.get(0);
                    var box = orders.getArea();
                    assertEquals(window.x() + layout.queue().x() + HomeLayout.PAD, box.x);
                    assertEquals(layout.queue().h() - HomeLayout.FRAME, box.height);
                    assertTrue(orders.getChildren().size() < entries.size());
                    if (step == 0) {
                        orders.getScrollData().scrollTo(orders.getScrollArea(), HomeLayout.pendingPitch() * 3);
                        orders.onUpdate();
                    }
                    assertEquals(3, orders.index(0));
                    if (listOnly) {
                        assertEquals(frame.body().w() - 2 * HomeLayout.PAD, box.width);
                        assertTrue(widgets.stream().noneMatch(VirtualGrid.class::isInstance));
                        int play = box.x + box.width - CommanderWidgets.VIRTUAL_GUTTER - 42;
                        Mockito.when(host.pointerX()).thenReturn(play);
                        var row = orders.getChildren().get(0);
                        try (var draw = Mockito.mockStatic(CommanderWidgets.class);
                             var icons = Mockito.mockStatic(com.gtnhrts.ui.glass.RtsIcons.class)) {
                            row.drawBackground(screen.getContext(), row.getWidgetTheme(screen.getCurrentTheme()));
                        }
                        click(screen, play, box.y + 12);
                        Mockito.verify(host).startEntry(entries.get(3));
                        Mockito.verify(host, Mockito.never()).cancelOrder(Mockito.any());
                        continue;
                    }
                    if (step == 1) {
                        var history = lists.get(1).getArea();
                        assertTrue(history.x > box.x + box.width);
                        assertTrue(widgets.stream().noneMatch(VirtualGrid.class::isInstance));
                        var row = orders.getChildren().get(0);
                        Mockito.when(host.pointerX()).thenReturn(box.x + 44);
                        try (var draw = Mockito.mockStatic(CommanderWidgets.class);
                             var icons = Mockito.mockStatic(com.gtnhrts.ui.glass.RtsIcons.class)) {
                            row.drawBackground(screen.getContext(), row.getWidgetTheme(screen.getCurrentTheme()));
                        }
                        click(screen, box.x + 44, box.y + 12);
                        Mockito.verify(host).showEntry(entries.get(3));
                    } else {
                        var recent = widgets.stream().filter(w -> w instanceof ListWidget && w != orders)
                                .findFirst().orElseThrow();
                        var grid = widgets.stream().filter(VirtualGrid.class::isInstance).findFirst().orElseThrow();
                        assertTrue(recent.getArea().x > box.x + box.width);
                        assertTrue(recent.getChildren().size() > 1, "Recent items wrap within the 30% column");
                        assertEquals(4, recent.getChildren().stream().mapToInt(line -> line.getChildren().size()).sum());
                        for (var line : recent.getChildren()) {
                            var last = line.getChildren().get(line.getChildren().size() - 1).getArea();
                            assertTrue(last.x + last.width <= recent.getArea().x + recent.getArea().width);
                        }
                        assertTrue(grid.getArea().x > box.x + box.width);
                        assertTrue(grid.getArea().y > recent.getArea().y + recent.getArea().height);
                        if (step == 2) {
                            // A recycled tile only accepts clicks after its visible item has been bound.
                            var tile = grid.getChildren().get(0);
                            try (var draw = Mockito.mockStatic(CommanderWidgets.class)) {
                                tile.drawBackground(screen.getContext(), tile.getWidgetTheme(screen.getCurrentTheme()));
                            }
                            click(screen, tile.getArea().x + 15, tile.getArea().y + 15);
                            Mockito.verify(host).orderPattern(SavedPattern.all().get(0));
                        }
                    }
                    if (step < 2) {
                        var tabs = widgets.stream().filter(w -> w.getArea().height == HomeLayout.TABS
                                && w.getChildren().size() == 2).findFirst().orElseThrow();
                        var tab = tabs.getChildren().get(1 - step).getArea();
                        click(screen, tab.x + tab.width / 2, tab.y + tab.height / 2);
                    }
                } finally { close(screen); }
            }
        }
    }

    @Test void realModularPanelResizesAndDispatchesToTheVisibleTab() {
        var bounds = new CommanderBounds(110, 30, 590, 400);
        var selected = new AtomicInteger(-1);
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 810, 460,
                "gtnhrts.dark", k -> {
                    k.tabs(k.header.left(400), new String[]{"总览","库存","合成","工作区","工具"}, 0, selected::set);
                    k.virtualList("test", k.body, 15000, 32, null, (i,w,h,over) -> {}, null);
                });
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class)) {
            assertTrue(screen.isOverlay());
            var root = screen.getPanelManager().getMainPanel();
            assertEquals(bounds.x(), root.getArea().x);
            assertEquals(bounds.y(), root.getArea().y);
            screen.getContext().updateState(bounds.x() + 120, bounds.y() + 15, 0);
            screen.onFrameUpdate();
            screen.onMousePressed(0);
            assertEquals(1, selected.get());
            var list = (CommanderWidgets.VirtualRows) root.getChildren().get(1);
            assertTrue(list.getChildren().size() < 20);
            list.getScrollData().scrollTo(list.getScrollArea(), 32 * 2000 + 5);
            assertEquals(2000, list.index(0));
            assertEquals(5, list.getScrollY());
            list.getScrollData().scrollTo(list.getScrollArea(), Integer.MAX_VALUE);
            assertTrue(list.index(0) < 15000);
            assertTrue(list.index(list.getChildren().size()) >= 15000);
        } finally {
            screen.getPanelManager().closeAll();
            screen.getPanelManager().dispose();
        }
    }
}
