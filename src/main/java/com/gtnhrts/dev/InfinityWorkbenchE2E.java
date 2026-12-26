package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** Optional Avaritiaddons regression. One slot holds far more than a cursor can carry. */
final class InfinityWorkbenchE2E {
    private static final int INITIAL = 2816, SLOT = 19;
    private static final int[] REQUESTS = {64, 64, 17, 32, 63, 1, 19, 128};
    private final ItemKey stone = ItemKeyAdapter.fromStack(new ItemStack(Blocks.cobblestone));
    private final ItemKey furnace = ItemKeyAdapter.fromStack(new ItemStack(Blocks.furnace));
    private enum Step { SETUP, SCAN, WITHDRAW, CRAFT, VERIFY }
    private Step step = Step.SETUP;
    private BlockPos3 chest;
    private LiquidCommanderScreen screen;
    private int index, received, nextTick;
    private boolean sawChest, sawBench;
    private volatile String failure;
    private volatile Receipt receipt;

    private record Receipt(int stock, int stone, int furnaces, boolean emptyCursor) {}

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (failure != null) throw new IllegalStateException(failure);
        var tasks = TaskManager.get();
        if (tick > 2400) throw new IllegalStateException(step + " " + index + " " + tasks.getLastNotice());
        if (tick < nextTick) return false;
        if (step == Step.SETUP) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            chest = feet.offset(0, 0, -2);
            server.add(() -> prepare(feet));
            step = Step.SCAN;
            nextTick = tick + 40;
            return false;
        }
        if (step == Step.SCAN) {
            screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
            mc.displayGuiScreen(screen);
            boolean started = tasks.startStorageIndex(false);
            check.accept(started, "Inspect the infinity chest from the open commander. " + tasks.getLastNotice());
            step = Step.WITHDRAW;
            return !started;
        }
        if (step == Step.CRAFT) {
            sawChest |= HeadlessContainerHelper.getActiveHeadlessGui() != null
                    && mc.thePlayer.openContainer.getClass().getSimpleName().equals("ContainerInfinityChest");
            sawBench |= HeadlessContainerHelper.getActiveHeadlessGui() instanceof GuiCrafting;
        }
        if (tasks.terminalBusy()) return false;
        if (step != Step.VERIFY) {
            receipt = null;
            server.add(this::measure);
            step = Step.VERIFY;
            return false;
        }
        Receipt actual = receipt;
        if (actual == null) return false;
        int crafted = index > REQUESTS.length ? 64 : 0;
        int expected = crafted > 0 ? 0 : received;
        int clientStone = count(mc.thePlayer, stone), clientFurnaces = count(mc.thePlayer, furnace);
        boolean ok = actual.stone == expected && actual.stock == INITIAL - expected - 8 * crafted
                && actual.furnaces == crafted && actual.emptyCursor
                && clientStone == expected && clientFurnaces == crafted
                && mc.thePlayer.inventory.getItemStack() == null && mc.currentScreen == screen;
        check.accept(ok, "Transfer " + index + ", expected stone=" + expected + ", furnaces=" + crafted
                + ", client=" + clientStone + "/" + clientFurnaces + ", server " + actual + ". " + tasks.getLastNotice());
        if (!ok) return true;
        if (crafted > 0) {
            check.accept(sawChest && sawBench, "The order fetched its shortfall and crafted behind the same screen");
            mc.displayGuiScreen(null);
            return true;
        }
        if (index == 0 && !StationRegistry.get().findStoragesContaining(stone).contains(chest)) {
            check.accept(false, "Scan did not find the oversized stack. " + tasks.getLastNotice());
            return true;
        }
        boolean started;
        if (index < REQUESTS.length) {
            int amount = REQUESTS[index];
            received += amount;
            step = Step.WITHDRAW;
            started = tasks.startFetchFromStorage(stone, amount);
        } else {
            ProductionQueue.get().setRequirePatterns(false);
            int entry = ProductionQueue.get().addOrIncrement(furnace, new ItemStack(Blocks.furnace), 64);
            step = Step.CRAFT;
            started = tasks.startQueueEntry(entry);
        }
        index++;
        if (!started) check.accept(false, "Could not start " + step + ". " + tasks.getLastNotice());
        return !started;
    }

    private void prepare(BlockPos3 feet) {
        try {
            var world = DimensionManager.getWorld(0);
            Block block = (Block) Class.forName("wanion.avaritiaddons.block.chest.infinity.BlockInfinityChest")
                    .getField("instance").get(null);
            world.setBlock(chest.x, chest.y, chest.z, block, 0, 3);
            world.setBlock(feet.x + 2, feet.y, feet.z, Blocks.crafting_table);
            var box = (IInventory) world.getTileEntity(chest.x, chest.y, chest.z);
            box.setInventorySlotContents(SLOT, new ItemStack(Blocks.cobblestone, INITIAL));
            box.markDirty();
            world.markBlockForUpdate(chest.x, chest.y, chest.z);
        } catch (Exception | LinkageError e) {
            failure = "This test requires Avaritiaddons and its dependencies. " + e;
        }
    }

    // Read the server's real slots on its own thread, after the driver reports completion.
    private void measure() {
        var world = DimensionManager.getWorld(0);
        var box = (IInventory) world.getTileEntity(chest.x, chest.y, chest.z);
        var player = (EntityPlayer) world.playerEntities.get(0);
        ItemStack stack = box.getStackInSlot(SLOT);
        int stock = stack != null && ItemKeyAdapter.stackMatches(stack, stone) ? stack.stackSize : 0;
        receipt = new Receipt(stock, count(player, stone), count(player, furnace), player.inventory.getItemStack() == null);
    }

    private static int count(EntityPlayer player, ItemKey key) {
        int n = 0;
        for (ItemStack stack : player.inventory.mainInventory)
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) n += stack.stackSize;
        return n;
    }
}
