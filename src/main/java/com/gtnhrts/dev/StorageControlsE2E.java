package com.gtnhrts.dev;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.screen.CommanderLayout;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.DimensionManager;
import org.lwjgl.input.Keyboard;

import java.awt.Rectangle;
import java.lang.reflect.Method;
import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Real pointer and keyboard events in an isolated world. Repeat with the minimum commander width. */
final class StorageControlsE2E {
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private LiquidCommanderScreen host;
    private LiquidWidgets ui;
    private Object page;
    private int step, next, barY;
    private boolean compact;
    private BlockPos3 feet, target, other;
    private volatile String failure;
    private Runnable cleanup;
    private int pressedX, pressedY;

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check, Consumer<String> screenshot) {
        if (tick < next) return false;
        Consumer<String> shot = name -> screenshot.accept(compact ? "narrow-" + name : name);
        boolean done = true;
        try {
            require(failure == null, failure);
            require(tick < 1500, "Storage page did not settle at step " + step);
            if (step >= 2) require(mc.currentScreen == host && !host.isModalOpen(), "Commander or modal changed");
            if (step >= 3 && step != 24)
                require(storageOpen(step == 22 || step == 23), "Unexpected storage view " + read(page, "view"));
            next = tick + 10;
            switch (step) {
                case 0 -> {
                    feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    target = feet.offset(2, 0, 0);
                    other = feet.offset(-2, 0, 0);
                    server.add(() -> {
                        try {
                            var world = DimensionManager.getWorld(0);
                            GtE2EScenario.resetTestChest(world, target);
                            GtE2EScenario.resetTestChest(world, other);
                        } catch (RuntimeException e) {
                            failure = "Setting up storage controls failed " + e;
                        }
                    });
                    next = tick + 45;
                }
                case 1 -> {
                    StationRegistry.get().scanAroundPlayer();
                    for (var pos : List.of(target, other)) {
                        require(!rules.isRemovedHere(pos, true) && rules.isStorageReadable(pos, feet)
                                && rules.isStorageWritable(pos, feet) && rules.transferMode(pos) == TransferMode.DEFAULT
                                && rules.depositPriority(pos) == 0, "Expected a fresh test chest at " + pos);
                    }
                    int previousWidth = RtsConfig.uiCommanderWidthPercent;
                    cleanup = () -> {
                        RtsConfig.uiCommanderWidthPercent = previousWidth;
                        for (var pos : List.of(target, other)) {
                            if (rules.removed(pos, true)) rules.setRemoved(List.of(pos), true, false);
                        }
                        rules.setStorageOptions(List.of(target, other), TransferMode.DEFAULT, 0);
                    };
                    if (compact) RtsConfig.uiCommanderWidthPercent = CommanderLayout.MIN_WIDTH_PERCENT;
                    host = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
                    mc.displayGuiScreen(host);
                    ui = (LiquidWidgets) read(host, "ui");
                    page = read(host, "workAreaPage");
                    next = tick + 28;
                }
                case 2 -> {
                    var bar = tabs();
                    barY = bar.getArea().y;
                    click(bounds(bar.getChildren().get(1)), 0);
                }
                case 3 -> {
                    shot.accept("storage-controls-grid.png");
                    var buttons = toolbar();
                    require(!compact || (boolean) read(page, "narrow"), "Minimum width did not reach narrow layout " + bounds(root()));
                    check.accept(true, "Storage tabs and four separate actions fit " + bounds(root()) + " " + buttons);
                    openChestMenu();
                }
                case 4 -> {
                    shot.accept("storage-controls-menu.png");
                    var labels = options().stream().map(o -> o.label).toList();
                    require(labels.stream().noneMatch(s -> s.matches(".*-?\\d+, *-?\\d+, *-?\\d+.*")
                            || s.equals("查看库存") || s.equals("Show observed stock") || s.equals("详情") || s.equals("Details")
                            || s.contains("设为产线输出") || s.contains("Set as line output")
                            || s.contains("名单") || s.contains("Whitelist") || s.contains("Hybrid")
                            || s.contains("存取方式") || s.startsWith("Access · ") || s.startsWith("Deposit priority")),
                            "Unexpected menu " + labels);
                    verifySummary("可取可存 · 0", "Take and put · 0");
                    option("拉黑", "Blacklist");
                    check.accept(true, "Single chest menu " + labels);
                    Rectangle box = popup();
                    var tab = tabs();
                    var actions = toolbar();
                    var outside = List.of(bounds(tab.getChildren().get(0)), bounds(tab.getChildren().get(2)),
                            actions.get(3), actions.get(1)).stream().filter(r -> !box.intersects(r))
                            .findFirst().orElseThrow(() -> new IllegalStateException("The menu obscures the entire toolbar"));
                    click(outside, 0);
                    require(!ui.isPopupOpen() && storageOpen(false) && read(page, "batch") == null,
                            "Outside click activated the underlying control");
                    check.accept(true, "Dismissal over a live toolbar button did not click through");
                }
                case 5 -> openChestMenu();
                case 6 -> choose("用途与优先级", "Use and priority");
                case 7 -> {
                    editor(TransferMode.DEFAULT, "0");
                    shot.accept("storage-controls-policies.png");
                    direction(false);
                }
                case 8 -> {
                    editor(TransferMode.FETCH_ONLY, "0");
                    direction(true);
                    editor(TransferMode.DISABLED, "0");
                    direction(false);
                }
                case 9 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "0");
                    shot.accept("storage-controls-direction.png");
                    adjust(false);
                }
                case 10 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "-1");
                    shot.accept("storage-controls-negative.png");
                    adjust(true);
                }
                case 11 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "0");
                    typePriority("-");
                    adjust(true);
                }
                case 12 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "-");
                    typePriority("125");
                }
                case 13 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "125");
                    verifySaved(TransferMode.DEFAULT, 0, 0);
                    shot.accept("storage-controls-priority.png");
                    finishEditor(true);
                }
                case 14 -> {
                    verifySaved(TransferMode.DEPOSIT_ONLY, 125, 0);
                    check.accept(true, "Take, put, both and paused selected via checkboxes. Signed stepper and text entry applied only to target");
                    openChestMenu();
                }
                case 15 -> {
                    verifySummary("只存 · 125", "Put only · 125");
                    shot.accept("storage-controls-review.png");
                    choose("用途与优先级", "Use and priority");
                }
                case 16 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "125");
                    direction(true);
                }
                case 17 -> {
                    editor(TransferMode.DEFAULT, "125");
                    typePriority("-125");
                }
                case 18 -> {
                    editor(TransferMode.DEFAULT, "-125");
                    finishEditor(false);
                }
                case 19 -> {
                    verifySaved(TransferMode.DEPOSIT_ONLY, 125, 0);
                    check.accept(true, "Cancel discarded both the edited use and the negative priority");
                    openChestMenu();
                }
                case 20 -> {
                    verifySummary("只存 · 125", "Put only · 125");
                    choose("拉黑", "Blacklist");
                }
                case 21 -> {
                    require(rules.isRemovedHere(target, true) && !rules.isStorageReadable(target, feet)
                            && !rules.isStorageWritable(target, feet) && !rules.isRemovedHere(other, true)
                            && rules.isStorageReadable(other, feet), "Blacklist affected the wrong chest");
                    click(footer(), 0);
                }
                case 22 -> {
                    shot.accept("storage-controls-blacklist.png");
                    openChestMenu();
                }
                case 23 -> choose("解除拉黑", "Unblock");
                case 24 -> {
                    verifySaved(TransferMode.DEPOSIT_ONLY, 125, 0);
                    check.accept(true, "Blacklisting and unblocking preserved the selected chest's use and priority");
                    if (storageOpen(true)) click(footer(), 0);
                }
                case 25 -> click(toolbar().get(3), 0);
                case 26 -> {
                    require(read(page, "batch") != null, "Multi-select did not start");
                    click(tile(target), 0);
                }
                case 27 -> click(tile(other), 0);
                case 28 -> {
                    var tools = barButtons();
                    require(tools.size() == 4, "Missing multiselect actions " + tools);
                    shot.accept("storage-controls-batch.png");
                    click(tools.get(2), 0);
                }
                case 29 -> {
                    editor(null, true, "");
                    typePriority("-125");
                }
                case 30 -> {
                    editor(null, true, "-125");
                    shot.accept("storage-controls-batch-priority.png");
                    finishEditor(true);
                }
                case 31 -> {
                    verifySaved(TransferMode.DEPOSIT_ONLY, -125, -125);
                    require(read(page, "batch") == null, "Apply did not exit multiselect");
                    check.accept(true, "Batch priority -125 left both directions unchanged");
                    click(toolbar().get(3), 0);
                }
                case 32, 42 -> click(tile(target), 0);
                case 33, 43 -> click(tile(other), 0);
                case 34, 44 -> click(barButtons().get(2), 0);
                case 35 -> {
                    editor(null, true, "-125");
                    direction(false);
                }
                case 36 -> {
                    editor(null, false, "-125");
                    shot.accept("storage-controls-mixed.png");
                    finishEditor(true);
                }
                case 37 -> {
                    verifyBoth(TransferMode.DISABLED, TransferMode.FETCH_ONLY);
                    shot.accept("storage-controls-paused-badge.png");
                    openChestMenu();
                }
                case 38 -> {
                    verifySummary("暂停存取 · -125", "Paused · -125");
                    shot.accept("storage-controls-paused-menu.png");
                    choose("用途与优先级", "Use and priority");
                }
                case 39 -> {
                    editor(TransferMode.DISABLED, "-125");
                    shot.accept("storage-controls-paused.png");
                    direction(true);
                }
                case 40 -> {
                    editor(TransferMode.FETCH_ONLY, "-125");
                    finishEditor(true);
                }
                case 41 -> {
                    verifyBoth(TransferMode.FETCH_ONLY, TransferMode.FETCH_ONLY);
                    shot.accept("storage-controls-resumed.png");
                    check.accept(true, "Mixed batch toggled only put. Paused chest stayed visible and resumed taking.");
                    click(toolbar().get(3), 0);
                }
                case 45 -> {
                    editor(TransferMode.FETCH_ONLY, "-125");
                    direction(false);
                }
                case 46 -> {
                    editor(TransferMode.DEFAULT, "-125");
                    direction(true);
                }
                case 47 -> {
                    editor(TransferMode.DEPOSIT_ONLY, "-125");
                    shot.accept("storage-controls-batch-put.png");
                    finishEditor(true);
                }
                case 48 -> {
                    verifyBoth(TransferMode.DEPOSIT_ONLY, TransferMode.DEPOSIT_ONLY);
                    check.accept(true, "Batch changed both to put only, preserving priority and blacklist membership");
                    if (!compact) {
                        cleanup.run();
                        cleanup = null;
                        mc.displayGuiScreen(null);
                        compact = true;
                        step = 1;
                        next = tick + 12;
                        done = false;
                        return false;
                    }
                    return true;
                }
                default -> throw new IllegalStateException("Unexpected step " + step);
            }
            step++;
            done = false;
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            shot.accept("storage-controls-fail-" + step + ".png");
            check.accept(false, "Storage interaction " + step + " " + e + " " + e.getCause());
            return true;
        } finally {
            if (done && cleanup != null) cleanup.run();
        }
    }

    private static void require(boolean condition, String explanation) {
        if (!condition) throw new IllegalStateException(explanation);
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static Method method(Class<?> type, String name, Class<?>... args) throws ReflectiveOperationException {
        var m = type.getDeclaredMethod(name, args);
        m.setAccessible(true);
        return m;
    }

    private IWidget root() throws ReflectiveOperationException {
        return ((ModularScreen) read(read(host, "commander"), "screen")).getMainPanel();
    }

    private boolean storageOpen(boolean removed) throws ReflectiveOperationException {
        return "STORAGE".equals(read(page, "tab").toString())
                && (removed ? "REMOVED" : "DEVICES").equals(read(page, "view").toString());
    }

    private void verifySaved(TransferMode mode, int priority, int otherPriority) {
        require(rules.transferMode(target) == mode && rules.depositPriority(target) == priority
                && rules.isStorageReadable(target, feet) == (mode != TransferMode.DEPOSIT_ONLY)
                && rules.isStorageWritable(target, feet) && !rules.isRemovedHere(target, true)
                && rules.transferMode(other) == TransferMode.DEFAULT && rules.depositPriority(other) == otherPriority
                && rules.isStorageReadable(other, feet) && rules.isStorageWritable(other, feet),
                "Unexpected chest settings " + rules.transferMode(target) + "/" + rules.depositPriority(target)
                        + " and " + rules.transferMode(other) + "/" + rules.depositPriority(other));
    }

    private void verifySummary(String zh, String en) throws ReflectiveOperationException {
        var label = option("用途与优先级", "Use and priority").label;
        require(label.endsWith(" · " + zh) || label.endsWith(" · " + en), "Stale storage summary " + label);
    }

    private LiquidWidgets.TextInput priority() throws ReflectiveOperationException {
        var input = (LiquidWidgets.TextInput) read(page, "priorityInput");
        require(input.visibleThisFrame && input.lastW > 0, "Priority input is not visible");
        return input;
    }

    private void verifyBoth(TransferMode first, TransferMode second) {
        for (var pos : List.of(target, other)) {
            var mode = pos.equals(target) ? first : second;
            require(rules.transferMode(pos) == mode && rules.depositPriority(pos) == -125
                    && rules.isStorageReadable(pos, feet) == mode.fetch()
                    && rules.isStorageWritable(pos, feet) == mode.deposit() && !rules.isRemovedHere(pos, true),
                    "Unexpected direction at " + pos + " expected " + mode + " got " + rules.transferMode(pos));
        }
    }

    private void editor(TransferMode mode, String number) throws ReflectiveOperationException {
        editor(mode.fetch(), mode.deposit(), number);
    }

    private void editor(Boolean fetch, Boolean deposit, String number) throws ReflectiveOperationException {
        var editor = read(page, "storageEditor");
        require(editor != null && !ui.isPopupOpen(), "Storage editor not visible");
        var input = priority();
        var directions = read(editor, "directions");
        require(java.util.Objects.equals(read(directions, "fetch"), fetch)
                        && java.util.Objects.equals(read(directions, "deposit"), deposit) && number.equals(input.value),
                "Storage draft " + directions + "/" + input.value + ", expected " + fetch + "/" + deposit + "/" + number);
    }

    private void direction(boolean take) throws ReflectiveOperationException {
        var input = priority();
        var boxes = buttons().stream().filter(b -> b.y < input.lastY && b.height == 30 && b.width > 70).toList();
        require(boxes.size() == 2, "Missing take/put checkboxes " + boxes);
        click(boxes.get(take ? 0 : 1), 0);
    }

    private void typePriority(String number) throws ReflectiveOperationException {
        var input = priority();
        click(new Rectangle(input.lastX, input.lastY, input.lastW, input.lastH), 0);
        require(input.id.equals(ui.getFocusedInputId()), "Priority did not receive focus");
        var key = method(LiquidCommanderScreen.class, "keyTyped", char.class, int.class);
        key.invoke(host, (char) 1, Keyboard.KEY_A);
        for (char ch : number.toCharArray()) key.invoke(host, ch, Keyboard.KEY_NONE);
        require(input.value.equals(number), "Expected " + number + " in priority field, got " + input.value);
    }

    private List<Rectangle> buttons() throws ReflectiveOperationException {
        return root().getChildren().stream().filter(ButtonWidget.class::isInstance).map(StorageControlsE2E::bounds)
                .sorted(Comparator.comparingInt(b -> b.x)).toList();
    }

    private void adjust(boolean increase) throws ReflectiveOperationException {
        var input = priority();
        var steppers = buttons().stream().filter(b -> b.y == input.lastY).toList();
        require(steppers.size() == 2, "Missing priority steppers " + steppers);
        click(steppers.get(increase ? 1 : 0), 0);
    }

    private void finishEditor(boolean apply) throws ReflectiveOperationException {
        var input = priority();
        var actions = buttons().stream().filter(b -> b.y > input.lastY && b.height == 32).toList();
        require(actions.size() == 2, "Missing cancel/apply buttons " + actions);
        click(actions.get(apply ? 1 : 0), 0);
    }

    private Rectangle footer() throws ReflectiveOperationException {
        return buttons().stream().filter(b -> b.y > barY && b.height == 26)
                .max(Comparator.comparingInt((Rectangle b) -> b.y).thenComparingInt(b -> b.x))
                .orElseThrow(() -> new IllegalStateException("Missing blacklist footer"));
    }

    private IWidget tabs() throws ReflectiveOperationException {
        return root().getChildren().stream().filter(w -> w instanceof Flow && w.getChildren().size() == 3
                && w.getChildren().stream().allMatch(ButtonWidget.class::isInstance))
                .min(Comparator.comparingInt(w -> w.getArea().y)).orElseThrow();
    }

    private List<Rectangle> barButtons() throws ReflectiveOperationException {
        return buttons().stream().filter(b -> b.y == barY).toList();
    }

    private List<Rectangle> toolbar() throws ReflectiveOperationException {
        var buttons = barButtons();
        require(buttons.size() == 4, "Expected four storage toolbar buttons at " + barY + " " + buttons);
        Rectangle previous = bounds(tabs());
        for (Rectangle next : buttons) {
            require(bounds(root()).contains(next) && !previous.intersects(next), "Clipped/overlapping toolbar " + previous + next);
            previous = next;
        }
        return buttons;
    }

    private static Rectangle bounds(IWidget widget) {
        var area = widget.getArea();
        return new Rectangle(area.x, area.y, area.width, area.height);
    }

    private void openChestMenu() throws ReflectiveOperationException {
        require(!ui.isPopupOpen() && read(page, "storageEditor") == null, "Previous editor did not close");
        click(tile(target), 1);
        require(ui.isPopupOpen("work_actions"), "Right-click did not open chest menu");
    }

    private Rectangle tile(BlockPos3 pos) throws ReflectiveOperationException {
        var grid = root().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("DeviceGrid"))
                .findFirst().orElseThrow(() -> new IllegalStateException("Storage grid missing"));
        var at = method(grid.getClass().getSuperclass(), "at", int.class);
        for (int i = 0; i < grid.getChildren().size(); ++i) {
            Object group = at.invoke(grid, i);
            if (group == null || method(group.getClass(), "member", BlockPos3.class).invoke(group, pos) == null) continue;
            require((boolean) method(group.getClass(), "single").invoke(group), "Test chests unexpectedly grouped");
            return bounds(grid.getChildren().get(i));
        }
        throw new IllegalStateException("No device tile for " + pos);
    }

    private void click(Rectangle r, int button) throws ReflectiveOperationException {
        int x = UiScaleFrame.toMcGuiX(r.getCenterX(), host.width);
        int y = UiScaleFrame.toMcGuiY(r.getCenterY(), host.height);
        pressedX = UiScaleFrame.fromMcGuiX(x, host.width);
        pressedY = UiScaleFrame.fromMcGuiY(y, host.height);
        require(r.contains(pressedX, pressedY), "Coordinate conversion missed " + r);
        for (var event : List.of("mouseClicked", "mouseMovedOrUp"))
            method(LiquidCommanderScreen.class, event, int.class, int.class, int.class).invoke(host, x, y, button);
    }

    private Rectangle popup() throws ReflectiveOperationException {
        require(ui.isPopupOpen("work_actions"), "Missing workspace popup");
        Object active = read(ui, "activePopup");
        require(pressedX == (int) read(active, "anchorX") && pressedY == (int) read(active, "anchorY"),
                "Popup used a stale pointer instead of " + pressedX + "," + pressedY);
        Rectangle box = new Rectangle((int) read(active, "popX"), (int) read(active, "popY"),
                (int) read(active, "popW"), (int) read(active, "popH"));
        require(new Rectangle(0, 0, UiScaleFrame.widthInt(), UiScaleFrame.heightInt()).contains(box),
                "Popup extends beyond the screen " + box);
        return box;
    }

    @SuppressWarnings("unchecked")
    private List<LiquidWidgets.MenuOption> options() throws ReflectiveOperationException {
        popup();
        return (List<LiquidWidgets.MenuOption>) read(read(ui, "activePopup"), "options");
    }

    private LiquidWidgets.MenuOption option(String zh, String en) throws ReflectiveOperationException {
        var options = options();
        return options.stream().filter(o -> o.label.equals(zh) || o.label.equals(en)
                || o.label.startsWith(zh + " · ") || o.label.startsWith(en + " · ")).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing " + en + " in " + options.stream().map(o -> o.label).toList()));
    }

    @SuppressWarnings("unchecked")
    private void choose(String zh, String en) throws ReflectiveOperationException {
        var item = option(zh, en);
        var hits = (List<LiquidWidgets.HitZone>) read(ui, "popupHits");
        var hit = hits.stream().filter(h -> h.onLeftClick == item.onSelect).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing painted control for " + item.label));
        var box = new Rectangle(hit.x, hit.y, hit.w, hit.h);
        require(popup().contains(box) && box.height >= 12, "Clipped action " + item.label + " " + box);
        click(box, 0);
    }
}
