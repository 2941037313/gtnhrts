package com.gtnhrts.dev;

import appeng.api.AEApi;
import appeng.api.config.Actionable;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.parts.IPartHost;
import appeng.api.storage.IMEInventoryHandler;
import appeng.api.storage.StorageChannel;
import appeng.api.storage.data.IAEItemStack;
import appeng.api.util.AEColor;
import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.client.gui.widgets.MEGuiTextField;
import appeng.client.me.ItemRepo;
import appeng.tile.storage.TileDrive;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Map;
import java.util.Queue;
import java.util.function.BiConsumer;

/** A finite ME storage cell supplies a full workbench order through the normal terminal path. */
final class Ae2WorkbenchE2E {
    private static final int[] REQUESTS = {17, 32, 63, 64, 117, 219};
    private final ItemKey stone = ItemKeyAdapter.fromStack(new ItemStack(Blocks.cobblestone));
    private final ItemKey furnace = ItemKeyAdapter.fromStack(new ItemStack(Blocks.furnace));
    private final boolean search;
    private int searchStep;
    private int completed;
    private final ItemKey glass = ItemKeyAdapter.fromStack(new ItemStack(Blocks.glass));
    private BlockPos3 terminal;
    private LiquidCommanderScreen screen;
    private volatile String failure;
    private volatile int network = -1;
    private int index, total, startedAt, nextTick, cursorPeak;
    private boolean inspecting, withdrawing, crafting, sawWorkbench, sawBatch, oneWave;

    Ae2WorkbenchE2E(boolean search) { this.search = search; }

    private int order(int total) {
        var recipe = InGameRecipeSource.get().enabledProductionRecipes(furnace).stream()
                .filter(r -> r.isCraftingRecipe() && r.primaryOutputCount == 1
                        && r.inputs.stream().allMatch(input -> input.accepts(stone)))
                .findFirst().orElseThrow();
        return ProductionQueue.get().addNewEntryWithPinnedRecipe(furnace, new ItemStack(Blocks.furnace),
                total, PinnedRecipeSpec.encodeIndexedChoice(recipe));
    }

    boolean tick(Minecraft mc, int tick, Queue<Runnable> tasks, BiConsumer<Boolean, String> check) {
        if (failure != null) throw new IllegalStateException(failure);
        if (tick < nextTick) return false;
        var manager = TaskManager.get();
        if (terminal == null) {
            terminal = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(0, 0, 2);
            tasks.add(this::place);
            nextTick = tick + 120;
            return false;
        }
        if (!inspecting) {
            // TileDrive creates its per-slot inventory in onReady, after the placement tick.
            tasks.add(this::measure);
            inspecting = manager.startStorageIndex(false);
            check.accept(inspecting, "Started terminal inspection. " + manager.getLastNotice());
            return !inspecting;
        }
        if (search) return filteredTerminal(mc, tick, tasks, check);
        if (crafting) {
            var job = manager.getActiveJob();
            if (job != null && job.getPlan().stages.size() == 1) {
                var stage = job.getPlan().stages.get(0);
                oneWave |= stage.batches == 64 && stage.recipe.isCraftingRecipe();
            }
            sawWorkbench |= mc.currentScreen == screen
                    && HeadlessContainerHelper.getActiveHeadlessGui() instanceof GuiCrafting;
            if (manager.terminalBusy()) return false;
            check.accept(oneWave, "A single workbench stage covers all 64 batches");
            check.accept(sawWorkbench && mc.currentScreen == screen && count(mc, furnace) == 64
                            && count(mc, stone) == 0 && mc.thePlayer.inventory.getItemStack() == null,
                    "Crafted 64 furnaces behind commander in " + (tick - startedAt) + " ticks. " + manager.getLastNotice());
            mc.displayGuiScreen(null);
            return true;
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (withdrawing && cursor != null) cursorPeak = Math.max(cursorPeak, cursor.stackSize);
        if (manager.terminalBusy()) return false;
        if (withdrawing) {
            withdrawing = false;
            int amount = REQUESTS[index++];
            total += amount;
            sawBatch |= amount < 64 && cursorPeak > 1;
            check.accept(count(mc, stone) == total && cursor == null,
                    "Requested " + amount + ", inventory=" + count(mc, stone) + ", peak cursor=" + cursorPeak
                            + ", ticks=" + (tick - startedAt) + ". " + manager.getLastNotice());
            network = -1;
            tasks.add(this::measure);
            nextTick = tick + 10;
            return false;
        }
        if (network < 0) return false;
        check.accept(network == 512 - total && count(mc, stone) == total,
                "Confirmed server cell=" + network + " inventory=" + count(mc, stone));
        if (index == 0) {
            boolean found = StationRegistry.get().findStoragesContaining(stone).contains(terminal);
            check.accept(found, "Indexed the physical ME terminal. " + manager.getLastNotice());
            if (!found) return true;
        }
        if (index < REQUESTS.length) {
            startedAt = tick;
            cursorPeak = 0;
            withdrawing = manager.startFetchFromStorage(stone, REQUESTS[index]);
            if (!withdrawing) check.accept(false, "Withdrawal could not start. " + manager.getLastNotice());
            return !withdrawing;
        }
        check.accept(sawBatch, "Partial requests receive multiple items on the same cursor");
        int entry = order(64);
        screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
        mc.displayGuiScreen(screen);
        startedAt = tick;
        crafting = manager.startQueueEntry(entry);
        if (!crafting) check.accept(false, "Workbench order could not start. " + manager.getLastNotice());
        return !crafting;
    }

    // 先手动搜索到空列表并快速退出，然后从指挥官直接下单，核对真实 ME 元件而非界面行数。
    private boolean filteredTerminal(Minecraft mc, int tick, Queue<Runnable> tasks, BiConsumer<Boolean, String> check) {
        var registry = StationRegistry.get();
        var manager = TaskManager.get();
        // Also sample between the two final assertions. Clearing a whole grid for one frame makes
        // an open order sheet oscillate between missing and available even if the final counts match.
        if (searchStep > 0 && registry.getStorageContentsSnapshot().getOrDefault(terminal, Map.of())
                .getOrDefault(glass, 0) != 17) {
            check.accept(false, "Unrelated glass disappeared during ME operation at tick " + tick + ", step " + searchStep);
            return true;
        }
        switch (searchStep) {
            case 0 -> {
                if (manager.terminalBusy() || network < 0) return false;
                check.accept(network == 512 && cached() == 512, "Initially observed all 512 cobblestone");
                int x = terminal.x, y = terminal.y, z = terminal.z;
                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, mc.thePlayer.getCurrentEquippedItem(),
                        x, y, z, 2, Vec3.createVectorHelper(x + .5, y + .5, z + .08));
                startedAt = tick;
            }
            case 1 -> {
                if (!(mc.currentScreen instanceof GuiMEMonitorable gui)
                        || !UnifiedStorageBridge.readAe2Snapshot(mc, mc.thePlayer.openContainer).available()) {
                    if (tick - startedAt < 80) return false;
                    check.accept(false, "ME crafting terminal did not open or sync");
                    return true;
                }
                String filter = "no_such_item_ae2";
                terminalField(gui, "searchField", MEGuiTextField.class).setText(filter);
                var repo = terminalField(gui, "repo", ItemRepo.class);
                repo.setSearchString(filter);
                repo.updateView();
                nextTick = tick + 6;
            }
            case 2 -> {
                var gui = (GuiMEMonitorable) mc.currentScreen;
                var repo = terminalField(gui, "repo", ItemRepo.class);
                var sample = UnifiedStorageBridge.readAe2Snapshot(mc, mc.thePlayer.openContainer);
                check.accept(repo.size() == 0 && !repo.getSearchString().isBlank() && sample.available()
                                && sample.entries().stream().anyMatch(e -> e.count == 512 && ItemKeyAdapter.stackMatches(e.template, stone)),
                        "Search hides every row while the ME network still has 512");
                mc.thePlayer.closeScreen();
                nextTick = tick + 3;
            }
            case 3 -> {
                check.accept(cached() == 512 && count(mc, stone) == 0
                                && registry.collectAvailableStock(mc.thePlayer).getOrDefault(stone, 0) == 512,
                        "Quick close kept 512 and the backpack has no cobblestone");
                screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                mc.displayGuiScreen(screen);
                startedAt = tick;
                if (!manager.startQueueEntry(order(1))) {
                    check.accept(false, "Order after search could not start. " + manager.getLastNotice());
                    return true;
                }
            }
            case 4 -> {
                var job = manager.getActiveJob();
                if (job != null) sawWorkbench |= job.getPlan().stages.stream()
                        .anyMatch(stage -> stage.station != null && stage.station.isAeCraftingStation());
                if (manager.terminalBusy()) return false;
                completed++;
                check.accept(sawWorkbench && count(mc, furnace) == completed && mc.thePlayer.inventory.getItemStack() == null,
                        "Order " + completed + " crafted in the ME grid with an empty cursor in "
                                + (tick - startedAt) + " ticks. " + manager.getLastNotice());
                network = -1;
                tasks.add(this::measure);
            }
            case 5 -> {
                if (network < 0) return false;
                int bag = count(mc, stone);
                var stock = registry.collectAvailableStock(mc.thePlayer);
                check.accept(network + bag == 512 - completed * 8 && cached() == network
                                && stock.getOrDefault(stone, 0) == network + bag && stock.getOrDefault(glass, 0) == 17,
                        "Order " + completed + " ME=" + network + ", bag=" + bag + ", cache=" + cached()
                                + ", unrelated glass=" + stock.getOrDefault(glass, 0));
                if (completed == 1) {
                    sawWorkbench = false;
                    startedAt = tick;
                    if (!manager.startQueueEntry(order(1))) {
                        check.accept(false, "Second order could not start. " + manager.getLastNotice());
                        return true;
                    }
                    searchStep = 4;
                    return false;
                }
                if (bag == 0) {
                    mc.displayGuiScreen(null);
                    return true;
                }
                startedAt = tick;
                if (!manager.startPutItemIntoContainer(terminal, stone, bag)) {
                    check.accept(false, "ME deposit could not start. " + manager.getLastNotice());
                    return true;
                }
            }
            case 6 -> {
                if (manager.terminalBusy()) return false;
                network = -1;
                tasks.add(this::measure);
            }
            case 7 -> {
                if (network < 0) return false;
                check.accept(network == 496 && cached() == network && count(mc, stone) == 0
                                && mc.thePlayer.inventory.getItemStack() == null
                                && registry.collectAvailableStock(mc.thePlayer).getOrDefault(glass, 0) == 17,
                        "Returned the remaining grid stock to ME in " + (tick - startedAt) + " ticks. ME=" + network
                                + ", cached=" + cached() + ", bag=" + count(mc, stone) + ". " + manager.getLastNotice());
                mc.displayGuiScreen(null);
                return true;
            }
        }
        searchStep++;
        return false;
    }

    private int cached() {
        var stock = StationRegistry.get().getStorageContentsSnapshot().get(terminal);
        return stock == null ? 0 : stock.getOrDefault(stone, 0);
    }

    private static <T> T terminalField(GuiMEMonitorable gui, String field, Class<T> type) {
        try {
            var declared = GuiMEMonitorable.class.getDeclaredField(field);
            declared.setAccessible(true);
            return type.cast(declared.get(gui));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    private static int count(Minecraft mc, ItemKey key) {
        int sum = 0;
        for (var item : mc.thePlayer.inventory.mainInventory)
            if (item != null && ItemKeyAdapter.stackMatches(item, key)) sum += item.stackSize;
        return sum;
    }

    private TileDrive drive() {
        return (TileDrive) DimensionManager.getWorld(0).getTileEntity(terminal.x, terminal.y, terminal.z + 1);
    }

    private void measure() {
        try {
            var cell = drive().getCellInvBySlot(0);
            var all = AEApi.instance().storage().createItemStack(new ItemStack(Blocks.cobblestone)).setStackSize(1024);
            var available = cell.extractItems(all, Actionable.SIMULATE, new BaseActionSource());
            network = available == null ? 0 : (int) available.getStackSize();
        } catch (Exception e) {
            failure = "Cannot verify the test ME cell " + e;
        }
    }

    @SuppressWarnings("unchecked")
    private void place() {
        try {
            var api = AEApi.instance();
            var definitions = api.definitions();
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayerMP) world.playerEntities.get(0);
            int x = terminal.x, y = terminal.y, z = terminal.z;
            if (!search) world.setBlock(x + 2, y, z - 2, Blocks.crafting_table);
            world.setBlock(x, y, z + 2, definitions.blocks().energyCellCreative().maybeBlock().get());
            world.setBlock(x, y, z + 1, definitions.blocks().drive().maybeBlock().get());
            var disk = definitions.items().cell1k().maybeStack(1).get();
            IMEInventoryHandler<IAEItemStack> cell = api.registries().cell().getCellInventory(disk, null, StorageChannel.ITEMS);
            var stack = api.storage().createItemStack(new ItemStack(Blocks.cobblestone)).setStackSize(512);
            if (cell.injectItems(stack, Actionable.MODULATE, new BaseActionSource()) != null)
                throw new IllegalStateException("Test disk rejected cobblestone");
            if (search && cell.injectItems(api.storage().createItemStack(new ItemStack(Blocks.glass, 17)),
                    Actionable.MODULATE, new BaseActionSource()) != null)
                throw new IllegalStateException("Test disk rejected glass");
            drive().getInternalInventory().setInventorySlotContents(0, disk);
            drive().markDirty();
            world.setBlock(x, y - 1, z, Blocks.stone);
            var cable = definitions.parts().cableGlass().stack(AEColor.Transparent, 1);
            cable.getItem().onItemUse(cable, player, world, x, y - 1, z, 1, .5f, 1f, .5f);
            var bus = (IPartHost) world.getTileEntity(x, y, z);
            var screen = (search ? definitions.parts().craftingTerminal() : definitions.parts().terminal()).maybeStack(1).get();
            if (bus.addPart(screen, ForgeDirection.NORTH, player) == null)
                throw new IllegalStateException("ME terminal placement failed");
            world.markBlockForUpdate(x, y, z);
        } catch (Exception e) {
            failure = "ME fixture setup failed " + e;
        }
    }
}
