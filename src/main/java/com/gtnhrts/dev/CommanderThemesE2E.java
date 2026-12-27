package com.gtnhrts.dev;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.ListWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.screen.CommanderIslandTransition;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidCommanderScreen.Route;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.ScreenShotHelper;
import net.minecraftforge.common.DimensionManager;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.function.Consumer;

/** ui_themes_e2e: compare presets in a fresh integrated world using actual settings buttons and game frames. */
final class CommanderThemesE2E {
    private static final List<String> THEMES = List.of("classic-dark", "trm-dark", "trm-light");
    private enum Step {
        OPEN, SELECT, DISMISS, HOME, INVENTORY, FLUIDS, ALL, SEARCH, SEARCH_RESULTS, RESET_SEARCH,
        PATTERNS, EDIT, CONFIRM, RETURN_TO_EDITOR, SETTINGS, APPEARANCE, BACK
    }
    private final Map<String, List<Rectangle>> layouts = new HashMap<>();
    private final String original = RtsConfig.uiThemeId, filter = RtsConfig.terminalFilter;
    private final String sort = RtsConfig.terminalSort;
    private final boolean stockOnly = RtsConfig.terminalStockOnly, reverse = RtsConfig.terminalReverseSort;
    private final boolean overrides = RtsConfig.uiUsePaletteOverrides, combined = RtsConfig.uiCombinedTerminal;
    // From Cozy, switch both dark presets on the same mounted screen and end on the initial preset.
    private final List<Integer> returnPath = switch (RtsTheme.byId(original).id) {
        case "classic-dark" -> List.of(1, 0);
        case "trm-dark" -> List.of(0, 1);
        default -> List.of(0, 1, 2);
    };
    private LiquidCommanderScreen host;
    private Step step = Step.OPEN;
    private List<?> unfiltered;
    private Object draft;
    private long savedVersion;
    private int theme, returnStep, cursorX, cursorY;
    private boolean scanning, settingsChanged;
    private volatile boolean ready;
    private volatile RuntimeException setupFailure;

    boolean tick(Minecraft mc, int ticks, Queue<Runnable> server, Consumer<String> pass) {
        try {
            return advance(mc, ticks, server, pass);
        } catch (ReflectiveOperationException | IOException | RuntimeException e) {
            String stage = !ready ? "chest" : host == null ? "index" : step.name();
            throw new IllegalStateException(THEMES.get(theme) + "/" + stage + " return=" + returnStep
                    + " active=" + RtsConfig.uiThemeId + " tick=" + ticks + " " + e, e);
        }
    }

    private boolean advance(Minecraft mc, int ticks, Queue<Runnable> server, Consumer<String> pass)
            throws ReflectiveOperationException, IOException {
        mc.guiAchievement.func_146257_b();
        require(ticks <= 1800, "Theme run timed out");
        if (setupFailure != null) throw setupFailure;
        if (ticks == 1) {
            var pos = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(2, 0, 1);
            server.add(() -> {
                try {
                    var world = DimensionManager.getWorld(0);
                    require(world != null && world.getWorldInfo().getWorldName().startsWith("gtnhrts-ui-")
                            && world.isAirBlock(pos.x, pos.y, pos.z), "Expected a fresh UI test world");
                    world.setBlock(pos.x, pos.y, pos.z, Blocks.chest);
                    var chest = (TileEntityChest) world.getTileEntity(pos.x, pos.y, pos.z);
                    var blocks = samples();
                    for (int i = 0; i < chest.getSizeInventory(); i++) {
                        var stack = i < blocks.size() ? new ItemStack(blocks.get(i), 64 - 3 * i)
                                : new ItemStack(Blocks.planks, 64);
                        chest.setInventorySlotContents(i, stack);
                    }
                    chest.markDirty();
                    ready = true;
                } catch (RuntimeException e) {
                    setupFailure = e;
                }
            });
        }
        if (host != null) Mouse.setCursorPosition(1, 1);
        if (!ready || ticks % 20 != 0) return false;
        if (!scanning) {
            scanning = TaskManager.get().startStorageIndex(false);
            return false;
        }
        if (TaskManager.get().terminalBusy()) return false;
        if (host == null) {
            var stock = StationRegistry.get().terminalStock();
            require(stock.containsValue(64) && stock.values().stream().anyMatch(n -> n > 99),
                    "Expected both a full stack and merged stacks in stock, got " + stock.values());
            var queue = ProductionQueue.get();
            var patterns = new LinkedHashMap<ItemKey, String>();
            for (var block : samples()) {
                var key = ItemKeyAdapter.fromStack(new ItemStack(block));
                InGameRecipeSource.get().enabledProductionRecipes(key).stream().filter(RecipeStep::isCraftingRecipe)
                        .findFirst().ifPresent(step -> patterns.put(key, PinnedRecipeSpec.encodeIndexedChoice(step)));
            }
            require(!patterns.isEmpty() && queue.savePatterns(patterns), "Could not save sample crafting patterns");
            cursorX = Mouse.getX();
            cursorY = Mouse.getY();
            settingsChanged = true;
            RtsConfig.uiCombinedTerminal = false;
            RtsConfig.terminalFilter = "ALL";
            host = new LiquidCommanderScreen(Route.HOME);
            mc.displayGuiScreen(host);
            return false;
        }
        require(mc.currentScreen == host, "Commander closed unexpectedly");
        if (host.shouldHideNeiForTransition() || CommanderIslandTransition.isRunning()) return false;
        switch (step) {
            case OPEN -> {
                openSettings(page(Route.HOME));
                step = Step.SELECT;
            }
            case SELECT -> {
                // Exercise a real change even when the first preset was already selected.
                if (theme == 0 && THEMES.get(0).equals(RtsTheme.active().id)) choose(1);
                else {
                    choose(theme);
                    step = Step.DISMISS;
                }
            }
            case DISMISS -> {
                root(true);
                dismissSettings();
                step = Step.HOME;
            }
            case HOME -> {
                var panel = page(Route.HOME);
                capture(mc, pass, panel);
                clickTab(panel, 6, 1);
                step = Step.INVENTORY;
            }
            case INVENTORY -> {
                var panel = page(Route.INVENTORY);
                unfiltered = List.copyOf(rows(panel, "ALL"));
                capture(mc, pass, panel);
                clickTab(panel, 4, 2);
                step = Step.FLUIDS;
            }
            case FLUIDS -> {
                var panel = page(Route.INVENTORY);
                rows(panel, "FLUIDS");
                clickTab(panel, 4, 0);
                step = Step.ALL;
            }
            case ALL -> {
                var panel = page(Route.INVENTORY);
                require(unfiltered.equals(rows(panel, "ALL")), "Restored inventory differs from original rows");
                pass.accept(THEMES.get(theme) + " inventory rows " + unfiltered.size() + " -> 0 -> " + unfiltered.size());
                if (theme == 0) {
                    var input = (LiquidWidgets.TextInput) field(host, "inCraftSearch");
                    click(new Rectangle(input.lastX, input.lastY, input.lastW, input.lastH));
                    require(host.handleFocusedInputKeyTyped('铁', 0), "Inventory search lost focus");
                    var buttons = controls(panel, false).stream().sorted(Comparator.comparingInt(r -> r.x)).toList();
                    click(buttons.get(buttons.size() - 4));
                    step = Step.SEARCH;
                } else {
                    clickTab(panel, 6, 2);
                    step = Step.PATTERNS;
                }
            }
            case SEARCH -> {
                var global = (LiquidWidgets.TextInput) field(host, "inGlobalSearch");
                var ui = (LiquidWidgets) field(host, "ui");
                require(global.id.equals(ui.getFocusedInputId()), "Global search did not keep focus");
                for (char ch : "zzzznomatch".toCharArray())
                    require(host.handleFocusedInputKeyTyped(ch, 0), "Global search rejected input");
                step = Step.SEARCH_RESULTS;
            }
            case SEARCH_RESULTS -> {
                var ui = (LiquidWidgets) field(host, "ui");
                var inventory = (LiquidWidgets.TextInput) field(host, "inCraftSearch");
                var box = new Rectangle(inventory.lastX, inventory.lastY, inventory.lastW, inventory.lastH);
                require(ui.isOverSearchOverlay((int) box.getCenterX(), (int) box.getCenterY()),
                        "Expected global results over the inventory search box " + box);
                click(box);
                click(box);
                require("铁".equals(inventory.value), "Double click on the global overlay erased the inventory search");
                require(host.handleFocusedInputKeyTyped('\0', Keyboard.KEY_ESCAPE), "Global search did not dismiss");
                pass.accept("Double click on empty global results left inventory search intact");
                step = Step.RESET_SEARCH;
            }
            case RESET_SEARCH -> {
                var panel = page(Route.INVENTORY);
                var input = (LiquidWidgets.TextInput) field(host, "inCraftSearch");
                var box = new Rectangle(input.lastX, input.lastY, input.lastW, input.lastH);
                click(box);
                click(box);
                require(input.value.isEmpty(), "Double click on the inventory search did not clear it");
                clickTab(panel, 6, 2);
                step = Step.PATTERNS;
            }
            case PATTERNS -> {
                var panel = page(Route.CRAFTING);
                capture(mc, pass, panel);
                var grid = panel.getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("VirtualGrid"))
                        .findFirst().orElseThrow(() -> new IllegalStateException("Missing pattern grid"));
                click(bounds(grid.getChildren().get(0)));
                step = Step.EDIT;
            }
            case EDIT -> {
                var editor = field(field(host, "terminal"), "editor");
                draft = field(editor, "draft");
                savedVersion = ProductionQueue.get().manualPinsRevision();
                require(host.isModalOpen() && draft != null, "Left click did not edit the saved pattern");
                var sheet = ((ModularScreen) field(field(editor, "modalWindow"), "screen")).getMainPanel();
                var header = controls(sheet, false).stream().sorted(Comparator.comparingInt(r -> r.x)).toList();
                require(header.size() >= 2, "Missing pattern editor header actions");
                click(header.get(header.size() - 2));
                step = Step.CONFIRM;
            }
            case CONFIRM -> {
                var overlays = (LiquidOverlays) field(host, "overlays");
                require(overlays.isOpen(), "Delete did not open confirmation");
                require(host.handleModalKeyTyped('\0', Keyboard.KEY_ESCAPE) && !overlays.isOpen() && host.isModalOpen(),
                        "Escape must dismiss only the uppermost sheet");
                step = Step.RETURN_TO_EDITOR;
            }
            case RETURN_TO_EDITOR -> {
                var editor = field(field(host, "terminal"), "editor");
                require(draft == field(editor, "draft") && savedVersion == ProductionQueue.get().manualPinsRevision(),
                        "Canceling delete lost or modified the pattern");
                require(host.handleModalKeyTyped('\0', Keyboard.KEY_ESCAPE) && !host.isModalOpen(),
                        "Second Escape did not return to patterns");
                pass.accept(THEMES.get(theme) + " canceled deletion, kept the same draft, then left the editor");
                step = Step.SETTINGS;
            }
            case SETTINGS -> {
                openSettings(page(Route.CRAFTING));
                step = Step.APPEARANCE;
            }
            case APPEARANCE -> {
                capture(mc, pass, root(true));
                if ((returnStep > 0 || theme == THEMES.size() - 1) && returnStep < returnPath.size()) {
                    theme = returnPath.get(returnStep++);
                    choose(theme);
                } else {
                    dismissSettings();
                    step = Step.BACK;
                }
            }
            case BACK -> {
                var panel = page(Route.CRAFTING);
                pass.accept("Settings -> patterns, active=" + RtsTheme.active().id);
                if (returnStep > 0) {
                    require(RtsTheme.active().id.equals(RtsTheme.byId(original).id), "Initial preset not restored");
                    return true;
                }
                clickTab(panel, 6, 0);
                theme++;
                step = Step.OPEN;
            }
        }
        return false;
    }

    private static List<Block> samples() {
        return List.of(Blocks.log, Blocks.planks, Blocks.cobblestone, Blocks.chest, Blocks.glass_pane,
                Blocks.crafting_table, Blocks.furnace, Blocks.stonebrick, Blocks.iron_block, Blocks.gold_block,
                Blocks.glowstone, Blocks.rail, Blocks.jukebox, Blocks.bookshelf, Blocks.redstone_block, Blocks.wooden_button,
                Blocks.ladder, Blocks.piston, Blocks.torch, Blocks.lever, Blocks.iron_bars);
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private IWidget page(Route expected) throws ReflectiveOperationException {
        var route = field(host, "route");
        require(!host.isModalOpen() && route == expected, "Expected " + expected + ", got " + route);
        require((boolean) field(host, "inventoryVisible") == (expected == Route.INVENTORY)
                && (boolean) field(host, "recipesVisible") == (expected == Route.CRAFTING),
                "Wrong terminal columns on " + route);
        return root(false);
    }

    private List<?> rows(IWidget panel, String expected) throws ReflectiveOperationException {
        var terminal = field(host, "terminal");
        var rows = (List<?>) field(terminal, "rows");
        var grid = field(terminal, "viewport");
        require(expected.equals(RtsConfig.terminalFilter), "Unexpected filter " + RtsConfig.terminalFilter);
        // Only solid items exist in the test chest. Changing tabs must also update the mounted item grid.
        require(expected.equals("FLUIDS") ? rows.isEmpty() && grid == null
                        : rows.size() >= samples().size() && grid != null && panel.getChildren().contains(grid),
                expected + " has " + rows.size() + " rows, grid=" + grid);
        return rows;
    }

    // Validate the mounted MUI theme as well as the selected preset. Existing windows can retain the old skin.
    private IWidget root(boolean modal) throws ReflectiveOperationException {
        Object holder = host;
        for (var name : modal ? List.of("overlays", "modalWindow", "screen") : List.of("commander", "screen")) {
            holder = field(holder, name);
            require(holder != null, "Missing mounted " + name);
        }
        var screen = (ModularScreen) holder;
        String actual = screen.getCurrentTheme().getId();
        require(CommanderSkin.themeId().equals(actual),
                "Mounted MUI theme " + actual + ", expected " + CommanderSkin.themeId());
        return screen.getMainPanel();
    }

    private static Rectangle bounds(IWidget widget) {
        var a = widget.getArea();
        return new Rectangle(a.x, a.y, a.width, a.height);
    }

    private static List<Rectangle> controls(IWidget panel, boolean modal) {
        if (!modal) return panel.getChildren().stream().filter(ButtonWidget.class::isInstance)
                .map(CommanderThemesE2E::bounds).filter(r -> r.y < panel.getArea().y + 30).toList();
        var content = panel.getChildren().stream().filter(ListWidget.class::isInstance)
                .max(Comparator.comparingInt(w -> w.getArea().x))
                .orElseThrow(() -> new IllegalStateException("Missing appearance settings list"));
        return content.getChildren().stream().filter(row -> row.getArea().height == 32)
                .flatMap(row -> row.getChildren().stream()).limit(THEMES.size()).map(CommanderThemesE2E::bounds).toList();
    }

    private void click(Rectangle target) throws ReflectiveOperationException {
        int x = UiScaleFrame.toMcGuiX(target.getCenterX(), host.width);
        int y = UiScaleFrame.toMcGuiY(target.getCenterY(), host.height);
        for (var name : List.of("mouseClicked", "mouseMovedOrUp")) {
            var event = LiquidCommanderScreen.class.getDeclaredMethod(name, int.class, int.class, int.class);
            event.setAccessible(true);
            event.invoke(host, x, y, 0);
        }
    }

    // Compact tabs reserve extra space for the selected caption. Always use the live cell bounds.
    private void clickTab(IWidget panel, int count, int index) throws ReflectiveOperationException {
        var bar = panel.getChildren().stream().filter(Flow.class::isInstance)
                .filter(row -> row.getChildren().size() == count
                        && row.getChildren().stream().allMatch(ButtonWidget.class::isInstance))
                .min(Comparator.comparingInt(row -> row.getArea().y))
                .orElseThrow(() -> new IllegalStateException("Missing " + count + "-tab row"));
        var tabs = bar.getChildren().stream().map(CommanderThemesE2E::bounds).toList();
        require(tabs.stream().allMatch(bounds(panel)::contains), "Clipped tabs " + tabs);
        click(tabs.get(index));
    }

    private void openSettings(IWidget panel) throws ReflectiveOperationException {
        var buttons = controls(panel, false).stream().sorted(Comparator.comparingInt(r -> r.x)).toList();
        require(buttons.size() >= 3, "Missing header actions");
        click(buttons.get(buttons.size() - 2)); // Gear immediately to the left of close.
        require(host.isModalOpen(), "Settings button did not open a modal");
    }

    private void dismissSettings() {
        require(host.handleModalKeyTyped('\0', Keyboard.KEY_ESCAPE) && !host.isModalOpen(),
                "Escape did not dismiss appearance settings");
    }

    private void choose(int index) throws ReflectiveOperationException {
        var choices = controls(root(true), true);
        require(choices.size() == THEMES.size(), "Missing theme choices " + choices);
        click(choices.get(index));
        require(THEMES.get(index).equals(RtsTheme.active().id) && !RtsConfig.uiUsePaletteOverrides,
                "Appearance button did not select " + THEMES.get(index));
    }

    private void capture(Minecraft mc, Consumer<String> pass, IWidget panel) throws IOException {
        var id = THEMES.get(theme);
        var name = step.name().toLowerCase(Locale.ROOT);
        boolean modal = step == Step.APPEARANCE;
        require(id.equals(RtsTheme.active().id) && host.isModalOpen() == modal, "Unexpected page or preset");
        boolean external = CommanderSkin.usesStoneborn();
        require(!external || id.equals("trm-dark"), "STONEBORN pack leaked into " + id);
        var area = bounds(panel);
        var boxes = controls(panel, modal);
        require(boxes.size() >= 3 && boxes.stream().allMatch(area::contains), "Clipped or missing controls " + boxes);
        var expected = layouts.computeIfAbsent(name, k -> boxes);
        require(expected.equals(boxes), "Controls moved from " + expected + " to " + boxes);
        var directory = new File(mc.mcDataDir, "screenshots");
        boolean live = returnStep > 0;
        var file = live ? File.createTempFile("theme-switch-", ".png", directory)
                : new File(directory, "theme-" + (theme + 1) + "-" + id + "-" + name + ".png");
        try {
            var result = ScreenShotHelper.saveScreenshot(mc.mcDataDir, file.getName(), mc.displayWidth,
                    mc.displayHeight, mc.getFramebuffer());
            require(result instanceof ChatComponentTranslation msg && "screenshot.success".equals(msg.getKey()),
                    "Could not save " + file + " (" + result + ")");
            var image = ImageIO.read(file);
            require(image != null && image.getWidth() == mc.displayWidth && image.getHeight() == mc.displayHeight,
                    "Missing or mis-sized frame " + file);
            String tone = panelTone(image, area, id);
            pass.accept((live ? "Live appearance -> " + id : file.getName()) + " controls=" + boxes.size()
                    + " " + tone + " usesStoneborn=" + external);
        } finally {
            if (live) Files.deleteIfExists(file.toPath());
        }
    }

    // Sample the full window, ignoring NEI and terrain. A neutral charcoal sheet fails even on a dark preset.
    private static String panelTone(BufferedImage image, Rectangle area, String id) {
        int cool = 0, warm = 0, light = 0, total = 0;
        double scale = UiScaleFrame.dpr();
        for (int y = area.y + 4; y < area.y + area.height - 4; y += 4) {
            for (int x = area.x + 4; x < area.x + area.width - 4; x += 4) {
                int rgb = image.getRGB((int) (x * scale), (int) (y * scale));
                int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                if (r <= g && g <= b && b - r >= 7 && b < 120) cool++;
                if (b <= g && g <= r && r - b >= 5 && r < 120) warm++;
                if (Math.min(Math.min(r, g), b) >= 135) light++;
                total++;
            }
        }
        require(total > 0, "Empty panel " + area);
        int matches = switch (id) {
            case "classic-dark" -> cool;
            case "trm-dark" -> warm;
            case "trm-light" -> light;
            default -> throw new IllegalStateException("Unknown preset " + id);
        };
        String summary = "cool=" + cool * 100 / total + "% warm=" + warm * 100 / total
                + "% light=" + light * 100 / total + "%";
        require(matches > total / 2, "Wrong panel tone for " + id + " " + summary);
        return summary;
    }

    void restore(Minecraft mc) {
        if (!settingsChanged) return;
        try {
            if (host != null && mc.currentScreen == host) mc.displayGuiScreen(null);
        } finally {
            RtsConfig.uiCombinedTerminal = combined;
            RtsConfig.terminalFilter = filter;
            RtsConfig.terminalSort = sort;
            RtsConfig.terminalStockOnly = stockOnly;
            RtsConfig.terminalReverseSort = reverse;
            RtsConfig.uiUsePaletteOverrides = overrides;
            RtsConfig.uiThemeId = original;
            RtsConfig.save();
            Mouse.setCursorPosition(cursorX, cursorY);
            settingsChanged = false;
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
