package com.gtnhrts.dev;

import appeng.api.AEApi;
import appeng.api.config.Actionable;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.parts.IPartHost;
import appeng.api.storage.IMEInventoryHandler;
import appeng.api.storage.StorageChannel;
import appeng.api.storage.data.IAEItemStack;
import appeng.api.util.AEColor;
import appeng.tile.storage.TileDrive;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Queue;
import java.util.function.BiConsumer;

/** A finite ME storage cell supplies a full workbench order through the normal terminal path. */
final class Ae2WorkbenchE2E {
    private static final int[] REQUESTS = {17, 32, 63, 64, 117, 219};
    private final ItemKey stone = ItemKeyAdapter.fromStack(new ItemStack(Blocks.cobblestone));
    private final ItemKey furnace = ItemKeyAdapter.fromStack(new ItemStack(Blocks.furnace));
    private BlockPos3 terminal;
    private LiquidCommanderScreen screen;
    private volatile String failure;
    private volatile int network = -1;
    private int index, total, startedAt, nextTick, cursorPeak;
    private boolean inspecting, withdrawing, crafting, sawWorkbench, sawBatch, oneWave;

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
        int entry = ProductionQueue.get().addOrIncrement(furnace, new ItemStack(Blocks.furnace), 64);
        screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
        mc.displayGuiScreen(screen);
        startedAt = tick;
        crafting = manager.startQueueEntry(entry);
        if (!crafting) check.accept(false, "Workbench order could not start. " + manager.getLastNotice());
        return !crafting;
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
            world.setBlock(x + 2, y, z - 2, Blocks.crafting_table);
            world.setBlock(x, y, z + 2, definitions.blocks().energyCellCreative().maybeBlock().get());
            world.setBlock(x, y, z + 1, definitions.blocks().drive().maybeBlock().get());
            var disk = definitions.items().cell1k().maybeStack(1).get();
            IMEInventoryHandler<IAEItemStack> cell = api.registries().cell().getCellInventory(disk, null, StorageChannel.ITEMS);
            var stack = api.storage().createItemStack(new ItemStack(Blocks.cobblestone)).setStackSize(512);
            if (cell.injectItems(stack, Actionable.MODULATE, new BaseActionSource()) != null)
                throw new IllegalStateException("Test disk rejected cobblestone");
            drive().getInternalInventory().setInventorySlotContents(0, disk);
            drive().markDirty();
            world.setBlock(x, y - 1, z, Blocks.stone);
            var cable = definitions.parts().cableGlass().stack(AEColor.Transparent, 1);
            cable.getItem().onItemUse(cable, player, world, x, y - 1, z, 1, .5f, 1f, .5f);
            var bus = (IPartHost) world.getTileEntity(x, y, z);
            var screen = definitions.parts().terminal().maybeStack(1).get();
            if (bus.addPart(screen, ForgeDirection.NORTH, player) == null)
                throw new IllegalStateException("ME terminal placement failed");
            world.markBlockForUpdate(x, y, z);
        } catch (Exception e) {
            failure = "ME fixture setup failed " + e;
        }
    }
}
