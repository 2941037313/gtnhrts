package com.gtnhrts.dev;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.ListWidget;
import com.cleanroommc.modularui.widgets.ToggleButton;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraftforge.common.DimensionManager;
import org.lwjgl.input.Keyboard;

import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 新建测试世界内，通过真实设置和仓储格菜单核对单箱授权、取消与关闭确认。 */
final class StorageScopeCheck {
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private int step, next;
    private BlockPos3 feet, chest, other;
    private LiquidCommanderScreen host;
    private LiquidWidgets ui;
    private Object overlays, settings, world;
    private String originalWorld;
    private StorageAccessConfig.StorageFilterMode originalMode;
    private volatile String serverError;

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check, Consumer<String> shot) {
        if (tick < next) return false;
        boolean finished = true;
        try {
            require(serverError == null, serverError);
            require(tick < 600, "Storage scope check timed out");
            rules.ensureLoadedCurrent();
            if (step > 0) require(mc.theWorld == world && originalWorld.equals(rules.worldId()), "World changed");
            if (step >= 2) require(mc.currentScreen == host, "Commander closed unexpectedly");
            if (step >= 4) require(host.isModalOpen() == (step < 8 || step >= 13), "Wrong settings state");
            next = tick + 10;
            switch (step) {
                case 0 -> {
                    require(mc.isSingleplayer() && mc.getIntegratedServer() != null && mc.thePlayer.dimension == 0
                            && mc.getIntegratedServer().getFolderName().startsWith("gtnhrts-ui-"), "Expected a fresh test save");
                    world = mc.theWorld;
                    originalWorld = rules.worldId();
                    require(!originalWorld.isEmpty() && !rules.onlyListedStorage() && emptyList() && !rules.isWhitelistCovered(),
                            "Expected unrestricted new save");
                    originalMode = rules.getFilterMode();
                    feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    chest = feet.offset(2, 0, 0);
                    other = feet.offset(-2, 0, 0);
                    server.add(() -> {
                        try {
                            var level = DimensionManager.getWorld(0);
                            GtE2EScenario.resetTestChest(level, chest);
                            GtE2EScenario.resetTestChest(level, other);
                        } catch (RuntimeException error) {
                            serverError = "Could not place test chest " + error;
                        }
                    });
                    next = tick + 45;
                }
                case 1 -> {
                    for (var pos : List.of(chest, other))
                        require(mc.theWorld.getBlock(pos.x, pos.y, pos.z) == Blocks.chest, "Test chest not loaded at " + pos);
                    StationRegistry.get().scanAroundPlayer();
                    require(accessible(chest, true) && accessible(other, true), "Both chests must initially allow reads and writes");
                    host = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
                    mc.displayGuiScreen(host);
                    ui = (LiquidWidgets) field(host, "ui");
                    overlays = field(host, "overlays");
                    settings = field(overlays, "settings");
                    next = tick + 28;
                }
                case 2 -> click(tabs().getChildren().get(1));
                case 3 -> {
                    var page = field(host, "workAreaPage");
                    require("STORAGE".equals(field(page, "tab").toString()), "Storage tab did not open");
                    shot.accept("storage-scope-workspace.png");
                    openStorageSettings();
                }
                case 4 -> {
                    var groups = (List<?>) field(settings, "GROUPS");
                    require(groups.get((int) field(settings, "page")) == SettingsSectionId.HELPERS, "Wrong settings group");
                    require(!rules.onlyListedStorage() && !confirming(), "Unexpected initial switch value");
                    toggle();
                    check.accept(true, "Workspace storage button opened Storage settings with restriction off");
                    shot.accept("storage-scope-off.png");
                    ui.setFocusedInputId("settings_search");
                    for (char c : RtsI18n.zhEn("指定仓储", "designated storage").toCharArray()) host.handleModalKeyTyped(c, 0);
                }
                case 5 -> {
                    require(RtsI18n.zhEn("指定仓储", "designated storage").equals(field(field(settings, "search"), "value")),
                            "Settings search did not receive the query");
                    shot.accept("storage-scope-search.png");
                    click(toggle());
                }
                case 6 -> {
                    require(restricted() && !confirming(), "Empty list did not stop ordinary chest access");
                    check.accept(true, "Global settings search found the switch and an empty list blocked chest reads and writes");
                    shot.accept("storage-scope-on.png");
                    host.handleModalKeyTyped((char) 0, Keyboard.KEY_ESCAPE);
                }
                case 7 -> {
                    require("".equals(field(field(settings, "search"), "value")), "Escape did not clear the search");
                    host.handleModalKeyTyped((char) 0, Keyboard.KEY_ESCAPE);
                }
                case 8 -> openChestMenu();
                case 9 -> {
                    require(restricted(), "Right-click alone changed the empty list");
                    shot.accept("storage-scope-designate.png");
                    choose(RtsI18n.zhEn("指定此仓储", "Use this storage"));
                }
                case 10 -> {
                    require(rules.onlyListedStorage() && rules.isInStorageWhitelist(chest)
                            && !rules.isInStorageWhitelist(other) && accessible(chest, true) && accessible(other, false),
                            "Designating one chest must grant read and write access only to that chest");
                    check.accept(true, "Right-click designation allowed the selected chest and kept the second chest blocked");
                    openChestMenu();
                }
                case 11 -> {
                    shot.accept("storage-scope-unselect.png");
                    choose(RtsI18n.zhEn("取消指定", "Unselect storage"));
                }
                case 12 -> {
                    require(rules.isWhitelistCovered() && restricted(),
                            "Last designation removed: mode=" + rules.onlyListedStorage()
                                    + " listEmpty=" + emptyList() + " protected=" + rules.isWhitelistCovered()
                                    + " bothDenied=" + (accessible(chest, false) && accessible(other, false)));
                    check.accept(true, "Unselecting the last chest kept both chests blocked for reads and writes");
                    openStorageSettings();
                }
                case 13 -> {
                    require(restricted() && !confirming(), "Reopening settings changed storage access");
                    click(toggle());
                }
                case 14 -> {
                    require(confirming() && restricted(), "Restriction lifted before confirmation");
                    shot.accept("storage-scope-confirm.png");
                    host.handleModalKeyTyped((char) 0, Keyboard.KEY_ESCAPE);
                }
                case 15 -> {
                    require(!confirming() && restricted(), "Escape changed storage access");
                    check.accept(true, "Escape cancelled broadening and left restricted mode active");
                    click(toggle());
                }
                case 16 -> {
                    require(confirming() && restricted(), "Missing second confirmation");
                    var confirm = modal().getChildren().stream().filter(ButtonWidget.class::isInstance)
                            .max(Comparator.<IWidget>comparingInt(w -> w.getArea().y).thenComparingInt(w -> w.getArea().x))
                            .orElseThrow();
                    click(confirm);
                }
                case 17 -> {
                    require(!confirming() && !rules.onlyListedStorage() && emptyList()
                            && accessible(chest, true) && accessible(other, true), "Confirmation did not restore access to both chests");
                    check.accept(true, "Explicit confirmation restored access without editing the storage list");
                    shot.accept("storage-scope-confirmed.png");
                    return true;
                }
                default -> throw new IllegalStateException("Unknown stage " + step);
            }
            step++;
            finished = false;
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            shot.accept("storage-scope-fail-" + step + ".png");
            check.accept(false, "Storage scope step " + step + " " + failure + " " + failure.getCause());
            return true;
        } finally {
            if (finished) {
                if (host != null && mc.currentScreen == host) mc.displayGuiScreen(null);
                if (originalMode != null && world == mc.theWorld && originalWorld.equals(rules.worldId())) {
                    if (rules.isInStorageWhitelist(chest)) rules.setStorageListed(chest, false);
                    if (emptyList() && rules.isWhitelistCovered()) rules.clearWhitelist();
                    rules.setFilterMode(originalMode);
                }
            }
        }
    }

    private boolean emptyList() {
        // Removing the last designation sets the legacy fail-closed marker, not a whitelist entry.
        return rules.getWhitelistPositions().isEmpty() && rules.getWhitelistRegions().isEmpty();
    }

    private boolean accessible(BlockPos3 pos, boolean expected) {
        return rules.isStorageReadable(pos, feet) == expected && rules.isStorageWritable(pos, feet) == expected;
    }

    private boolean restricted() {
        return rules.onlyListedStorage() && emptyList() && accessible(chest, false) && accessible(other, false);
    }
    private boolean confirming() throws ReflectiveOperationException { return field(settings, "confirmation") != null; }

    private IWidget root() throws ReflectiveOperationException {
        return ((ModularScreen) field(field(host, "commander"), "screen")).getMainPanel();
    }

    private IWidget modal() throws ReflectiveOperationException {
        return ((ModularScreen) field(field(overlays, "modalWindow"), "screen")).getMainPanel();
    }

    private IWidget tabs() throws ReflectiveOperationException {
        return root().getChildren().stream().filter(w -> w instanceof Flow && w.getChildren().size() == 3
                        && w.getChildren().stream().allMatch(ButtonWidget.class::isInstance))
                .min(Comparator.comparingInt(w -> w.getArea().y)).orElseThrow();
    }

    private IWidget toggle() throws ReflectiveOperationException {
        var content = modal().getChildren().stream().filter(ListWidget.class::isInstance)
                .max(Comparator.comparingInt(w -> w.getArea().x)).orElseThrow();
        return content.getChildren().get(1).getChildren().stream().filter(ToggleButton.class::isInstance)
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing first storage setting"));
    }

    private void openStorageSettings() throws ReflectiveOperationException {
        int top = tabs().getArea().y;
        var buttons = root().getChildren().stream().filter(ButtonWidget.class::isInstance)
                .filter(w -> w.getArea().y == top).sorted(Comparator.comparingInt(w -> w.getArea().x)).toList();
        click(buttons.get(1));
    }

    private void openChestMenu() throws ReflectiveOperationException {
        require(!ui.isPopupOpen(), "Previous menu did not close");
        var grid = root().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("DeviceGrid"))
                .findFirst().orElseThrow(() -> new IllegalStateException("Storage grid missing"));
        var at = grid.getClass().getSuperclass().getDeclaredMethod("at", int.class);
        at.setAccessible(true);
        for (int i = 0; i < grid.getChildren().size(); i++) {
            var group = at.invoke(grid, i);
            if (group == null) continue;
            var member = group.getClass().getDeclaredMethod("member", BlockPos3.class);
            member.setAccessible(true);
            if (member.invoke(group, chest) == null) continue;
            var single = group.getClass().getDeclaredMethod("single");
            single.setAccessible(true);
            require((boolean) single.invoke(group), "Expected a standalone test chest");
            var box = grid.getChildren().get(i).getArea();
            click(box.x + box.width / 2d, box.y + box.height / 2d, 1);
            require(ui.isPopupOpen("work_actions"), "Right-click did not open the storage menu");
            return;
        }
        throw new IllegalStateException("Test chest missing from grid at " + chest);
    }

    @SuppressWarnings("unchecked")
    private void choose(String label) throws ReflectiveOperationException {
        var options = (List<LiquidWidgets.MenuOption>) field(field(ui, "activePopup"), "options");
        var item = options.stream().filter(o -> o.label.equals(label)).findFirst()
                .orElseThrow(() -> new IllegalStateException(label + " missing in " + options.stream().map(o -> o.label).toList()));
        var hits = (List<LiquidWidgets.HitZone>) field(ui, "popupHits");
        var box = hits.stream().filter(h -> h.onLeftClick == item.onSelect).findFirst()
                .orElseThrow(() -> new IllegalStateException("Menu did not paint " + label));
        click(box.x + box.w / 2d, box.y + box.h / 2d, 0);
    }

    private void click(IWidget widget) throws ReflectiveOperationException {
        var area = widget.getArea();
        click(area.x + area.width / 2d, area.y + area.height / 2d, 0);
    }

    private void click(double logicalX, double logicalY, int button) throws ReflectiveOperationException {
        int x = UiScaleFrame.toMcGuiX(logicalX, host.width);
        int y = UiScaleFrame.toMcGuiY(logicalY, host.height);
        for (var name : List.of("mouseClicked", "mouseMovedOrUp")) {
            var method = LiquidCommanderScreen.class.getDeclaredMethod(name, int.class, int.class, int.class);
            method.setAccessible(true);
            method.invoke(host, x, y, button);
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
