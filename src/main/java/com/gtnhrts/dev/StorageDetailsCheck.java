package com.gtnhrts.dev;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.FluidDisplayWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.screen.CommanderLayout;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 先显式盘点一次，再单击仓储格浏览已观测库存，验证浏览不会重新开箱。 */
final class StorageDetailsCheck {
    private final StorageAndSleepProbe inspection = StorageAndSleepProbe.superTankOnly();
    private BlockPos3 tank, chest, empty;
    private int step, next, oldWidth, selected;
    private boolean narrow;
    private volatile int windowBefore = -1, windowAfter = -1;
    private volatile String serverError;
    private Object world, page;
    private LiquidCommanderScreen host;
    private ItemKey water, iron, gold;

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check, Consumer<String> screenshot) {
        Consumer<String> shot = name -> screenshot.accept(narrow ? "narrow-" + name : name);
        boolean finished = false;
        try {
            require(serverError == null, serverError);
            require(tick < 1900, "Timed out " + TaskManager.get().getLastNotice());
            if (step > 0) require(world == mc.theWorld, "Test world changed");
            if (host != null) {
                require(mc.currentScreen == host && !host.isModalOpen(), "Commander closed or a modal opened");
                require(!TaskManager.get().hasWorkspaceOperations() && HeadlessContainerHelper.getOpenServerContainer(mc) == null,
                        "Browsing started a container action");
            }
            if (tick < next) return false;
            next = tick + 10;
            switch (step) {
                case 0 -> {
                    require(mc.isSingleplayer() && mc.getIntegratedServer() != null && mc.thePlayer.dimension == 0
                            && mc.getIntegratedServer().getFolderName().startsWith("gtnhrts-ui-"), "Expected a fresh test save");
                    world = mc.theWorld;
                    var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    chest = feet.offset(2, 0, 0);
                    empty = feet.offset(-2, 0, 0);
                    tank = feet.offset(0, 0, -2);
                    water = ItemKeyAdapter.fromFluid(new FluidStack(FluidRegistry.WATER, 16_000));
                    iron = ItemKeyAdapter.fromStack(new ItemStack(Items.iron_ingot));
                    gold = ItemKeyAdapter.fromStack(new ItemStack(Items.gold_ingot));
                    server.add(this::prepareChests);
                    next = tick + 1;
                }
                case 1 -> {
                    next = tick + 1;
                    if (!inspection.tick(mc, tick, server, check)) return false;
                    var registry = StationRegistry.get();
                    require(registry.getStoredCountIn(tank, water) == 16_000
                                    && registry.getStoredCountIn(chest, iron) == 23 && registry.getStoredCountIn(chest, gold) == 7
                                    && registry.hasCachedStorage(empty),
                            "Initial inspection did not record the tank, stocked chest and empty trapped chest");
                    next = tick + 8;
                }
                case 2 -> {
                    if (windowBefore < 0) {
                        server.add(() -> recordWindow(true));
                        return false;
                    }
                    if (!narrow) oldWidth = RtsConfig.uiCommanderWidthPercent;
                    RtsConfig.uiCommanderWidthPercent = narrow ? CommanderLayout.MIN_WIDTH_PERCENT : CommanderLayout.MAX_WIDTH_PERCENT;
                    host = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
                    mc.displayGuiScreen(host);
                    page = field(host, "workAreaPage");
                    next = tick + 28;
                }
                case 3 -> click(tabs().getChildren().get(1));
                case 4 -> {
                    require("STORAGE".equals(field(page, "tab").toString()), "Expected storage tab");
                    require(narrow == (boolean) field(page, "narrow"),
                            "Expected " + (narrow ? "compact" : "split") + " layout at " + mc.displayWidth + "x"
                                    + mc.displayHeight + " root width " + root().getArea().width + ". Check NEI docking");
                    require(!(boolean) call(page, "detailOpen"), "Initial highlight opened storage details");
                    check.accept(true, "Single-fluid grid preview before selection: " + assertGridPreview());
                    shot.accept("storage-details-summary.png");
                    click(tile(tank));
                }
                case 5 -> {
                    var target = sequence().get(selected);
                    var contents = target.equals(tank) ? Map.of(water, 16_000)
                            : target.equals(chest) ? Map.of(iron, 23, gold, 7) : Map.<ItemKey, Integer>of();
                    String status = assertDetails(target, contents);
                    String title = target.equals(tank) ? "water 16000 mB" : target.equals(chest) ? "23 iron and 7 gold" : "empty chest";
                    check.accept(true, (narrow ? "Compact" : "Split") + " storage details: " + title + " (" + status + ")");
                    if (selected == 0) shot.accept("storage-details-tank.png");
                    if (selected == 1) shot.accept("storage-details-items.png");
                    if (selected == 2) shot.accept("storage-details-empty.png");
                    if (selected == sequence().size() - 1) {
                        if (!narrow) {
                            mc.displayGuiScreen(null);
                            host = null;
                            narrow = true;
                            selected = 0;
                            step = 2;
                        } else {
                            server.add(() -> recordWindow(false));
                            step = 7;
                        }
                    } else if (narrow) {
                        // 单列详情会收起整个网格。上一台和下一台只能在同组内切换。
                        click(backButton());
                        step = 6;
                    } else {
                        click(tile(sequence().get(++selected)));
                    }
                    return false;
                }
                case 6 -> {
                    assertSelection(sequence().get(selected), false);
                    click(tile(sequence().get(++selected)));
                    step = 5;
                    return false;
                }
                case 7 -> {
                    if (windowAfter < 0) return false;
                    require(windowBefore == windowAfter, "New server container opened " + windowBefore + " -> " + windowAfter);
                    check.accept(true, "Returned to the tank with no new server window or client storage job during browsing");
                    finished = true;
                }
                default -> throw new IllegalStateException("Unknown stage " + step);
            }
            step++;
            return finished;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            finished = true;
            shot.accept("storage-details-fail-" + step + ".png");
            check.accept(false, "Storage details step " + step + " " + error + " " + error.getCause());
            return true;
        } finally {
            if (finished) {
                if (host != null && mc.currentScreen == host) mc.displayGuiScreen(null);
                if (oldWidth != 0) RtsConfig.uiCommanderWidthPercent = oldWidth;
            }
        }
    }

    private void prepareChests() {
        try {
            var level = DimensionManager.getWorld(0);
            var box = GtE2EScenario.resetTestChest(level, chest);
            box.setInventorySlotContents(0, new ItemStack(Items.iron_ingot, 23));
            box.setInventorySlotContents(1, new ItemStack(Items.gold_ingot, 7));
            box.markDirty();
            level.setBlock(empty.x, empty.y, empty.z, Blocks.trapped_chest);
            require(level.getTileEntity(empty.x, empty.y, empty.z) instanceof TileEntityChest, "Empty chest missing");
            for (var pos : List.of(chest, empty)) level.setBlockToAir(pos.x, pos.y + 1, pos.z);
        } catch (RuntimeException error) {
            serverError = "Could not prepare test chests " + error;
        }
    }

    private void recordWindow(boolean before) {
        try {
            var players = DimensionManager.getWorld(0).playerEntities;
            require(players.size() == 1, "Expected one player in the test world");
            var player = (EntityPlayerMP) players.get(0);
            require(player.openContainer == player.inventoryContainer, "Server still holds an open container");
            if (before) windowBefore = player.currentWindowId;
            else windowAfter = player.currentWindowId;
        } catch (RuntimeException error) {
            serverError = "Checking server window failed " + error;
        }
    }

    private void assertSelection(BlockPos3 pos, boolean open) throws ReflectiveOperationException {
        var drawer = call(page, "drawer");
        require(pos.equals(field(drawer, "selected")) && open == (boolean) call(page, "detailOpen"),
                "Wrong selection or drawer state at " + pos);
    }

    private List<BlockPos3> sequence() { return List.of(tank, chest, empty, tank); }

    private IWidget backButton() throws ReflectiveOperationException {
        var bar = tabs().getArea();
        return root().getChildren().stream().filter(ButtonWidget.class::isInstance)
                .filter(w -> w.getArea().y > bar.y + bar.height && w.getArea().height == 26)
                .min(Comparator.<IWidget>comparingInt(w -> w.getArea().y).thenComparingInt(w -> w.getArea().x))
                .orElseThrow(() -> new IllegalStateException("Missing Back button in compact storage details"));
    }

    @SuppressWarnings("unchecked")
    private String assertDetails(BlockPos3 pos, Map<ItemKey, Integer> expected) throws ReflectiveOperationException {
        assertSelection(pos, true);
        require(pos.equals(field(page, "stockPos")), "Stale detail binding at " + pos);
        var status = field(page, "stockStatus").toString();
        var contents = (List<Map.Entry<ItemKey, Integer>>) field(page, "stock");
        require(contents.size() == expected.size() && contents.containsAll(expected.entrySet()),
                "Bound contents at " + pos + " were " + contents + ", expected " + expected);
        require(expected.isEmpty() ? status.equals("EMPTY") : status.equals("RECORDED") || status.equals("HISTORICAL"),
                "Wrong stock status at " + pos + " " + status);
        var icons = root().getChildren().stream().filter(FluidDisplayWidget.class::isInstance).toList();
        require(icons.size() == (pos.equals(tank) ? 1 : 0), "Missing or stale single-fluid icon at " + pos);
        if (!icons.isEmpty() && !narrow) {
            var list = grid().getArea();
            require(icons.get(0).getArea().x >= list.x + list.width, "Tank icon did not appear in the right-hand details");
        }
        return status;
    }

    private String assertGridPreview() throws ReflectiveOperationException {
        var grid = grid();
        var at = grid.getClass().getSuperclass().getDeclaredMethod("at", int.class);
        at.setAccessible(true);
        String description = null;
        var positions = new java.util.ArrayList<BlockPos3>();
        for (int i = 0; i < grid.getChildren().size(); i++) {
            var group = at.invoke(grid, i);
            if (group == null) continue;
            var device = call(group, "first");
            positions.add(((com.gtnhrts.world.WorldStation) call(device, "station")).pos);
            var preview = call(device, "fluid");
            if (preview == null) continue;
            require(description == null && ((com.gtnhrts.world.WorldStation) call(device, "station")).pos.equals(tank)
                    && water.equals(call(preview, "key")) && (int) call(preview, "amount") == 16_000, "Wrong fluid on device grid");
            description = (String) call(preview, "description");
        }
        require(positions.contains(chest) && positions.contains(empty)
                        && Math.abs(positions.indexOf(chest) - positions.indexOf(empty)) == 1,
                "Tank separated two chest tiles " + positions);
        require(description != null && description.contains("16,000 L"), "Missing tank preview before opening details");
        return description;
    }

    private IWidget grid() throws ReflectiveOperationException {
        return root().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("DeviceGrid"))
                .findFirst().orElseThrow(() -> new IllegalStateException("Storage grid missing"));
    }

    private IWidget tile(BlockPos3 pos) throws ReflectiveOperationException {
        var grid = grid();
        var at = grid.getClass().getSuperclass().getDeclaredMethod("at", int.class);
        at.setAccessible(true);
        for (int i = 0; i < grid.getChildren().size(); i++) {
            var group = at.invoke(grid, i);
            if (group == null) continue;
            var member = group.getClass().getDeclaredMethod("member", BlockPos3.class);
            member.setAccessible(true);
            if (member.invoke(group, pos) == null) continue;
            require((boolean) call(group, "single"), "Expected standalone storage at " + pos);
            return grid.getChildren().get(i);
        }
        throw new IllegalStateException("No storage tile for " + pos);
    }

    private IWidget root() throws ReflectiveOperationException {
        return ((ModularScreen) field(field(host, "commander"), "screen")).getMainPanel();
    }

    private IWidget tabs() throws ReflectiveOperationException {
        return root().getChildren().stream().filter(w -> w instanceof Flow && w.getChildren().size() == 3
                        && w.getChildren().stream().allMatch(ButtonWidget.class::isInstance))
                .min(Comparator.comparingInt(w -> w.getArea().y)).orElseThrow();
    }

    private void click(IWidget widget) throws ReflectiveOperationException {
        var area = widget.getArea();
        int x = UiScaleFrame.toMcGuiX(area.x + area.width / 2d, host.width);
        int y = UiScaleFrame.toMcGuiY(area.y + area.height / 2d, host.height);
        int px = UiScaleFrame.fromMcGuiX(x, host.width), py = UiScaleFrame.fromMcGuiY(y, host.height);
        require(px >= area.x && px < area.x + area.width && py >= area.y && py < area.y + area.height,
                "Scaled click missed " + area);
        for (var name : List.of("mouseClicked", "mouseMovedOrUp")) {
            var method = LiquidCommanderScreen.class.getDeclaredMethod(name, int.class, int.class, int.class);
            method.setAccessible(true);
            method.invoke(host, x, y, 0);
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static Object call(Object owner, String name) throws ReflectiveOperationException {
        var method = owner.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(owner);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
