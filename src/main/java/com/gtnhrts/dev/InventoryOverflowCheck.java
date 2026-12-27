package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** A real 2x2 crafting order must make several trips without consuming the player's hotbar. */
final class InventoryOverflowCheck {
    private static final int BATCHES = 128;
    private static final int COUNT = 9 * BATCHES;
    private final ItemStack output = new ItemStack(Items.gold_nugget);
    private final ItemKey nuggets = ItemKeyAdapter.fromStack(output);
    private final ItemKey ingot = ItemKeyAdapter.fromStack(new ItemStack(Items.gold_ingot));
    private BlockPos3 destination, protectedChest;
    private int readyAt, started, finished;
    private volatile Receipt measured;
    private Runnable restore;
    private record Receipt(int bag, int stored, int left, int filler, int rejected, boolean hotbar, boolean cursor) {}

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        boolean done = true;
        try {
            done = advance(mc, tick, server, check);
            return done;
        } finally {
            if (done && restore != null) restore.run();
        }
    }

    private boolean advance(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        if (readyAt == 0) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            destination = feet.offset(-2, 0, 1);
            protectedChest = feet.offset(-2, 0, -1);
            server.accept(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            readyAt = tick + 60;
            return false;
        }
        var tasks = TaskManager.get();
        if (tick < readyAt) return false;
        if (started == 0) {
            var book = InGameRecipeSource.get();
            if (!book.isIndexed() && tick < readyAt + 600) return false;
            var rules = StorageAccessConfig.get();
            var original = rules.transferMode(destination);
            var blocked = rules.transferMode(protectedChest);
            int rank = rules.depositPriority(destination);
            int otherRank = rules.depositPriority(protectedChest);
            restore = () -> {
                rules.setStorageOptions(List.of(destination), original, rank);
                rules.setStorageOptions(List.of(protectedChest), blocked, otherRank);
            };
            rules.setStorageOptions(List.of(destination), StorageAccessConfig.TransferMode.DEPOSIT_ONLY, 100);
            rules.setStorageOptions(List.of(protectedChest), StorageAccessConfig.TransferMode.FETCH_ONLY, 150);
            StationRegistry.get().scanAroundPlayer();
            var recipe = book.enabledProductionRecipes(nuggets).stream().filter(RecipeStep::isCraftingRecipe)
                    .filter(r -> r.primaryOutputCount == 9 && r.inputs.size() == 1 && r.inputs.get(0).accepts(ingot))
                    .findFirst().orElse(null);
            boolean ready = recipe != null && count(mc.thePlayer.inventory, ingot) == BATCHES
                    && mc.thePlayer.inventory.getFirstEmptyStack() < 0 && hotbar(mc.thePlayer);
            check.accept(ready, "Gold nugget recipe=" + recipe + ", ingots=" + count(mc.thePlayer.inventory, ingot)
                    + ", first free=" + mc.thePlayer.inventory.getFirstEmptyStack() + ", hotbar="
                    + hotbar(mc.thePlayer) + ", deposit-only chest " + destination);
            if (!ready) return true;
            int row = ProductionQueue.get().addWithPinnedRecipe(nuggets, output, COUNT, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            started = tick;
            boolean ok = tasks.startQueueEntry(row);
            check.accept(ok, "Start order of " + COUNT + " nuggets");
            return !ok;
        }
        if (tasks.terminalBusy() && tick < started + 2400) return false;
        if (finished == 0) { finished = tick; return false; }
        if (tick < finished + 15) return false;
        if (measured == null) { server.accept(this::measure); return false; }
        int local = count(mc.thePlayer.inventory, nuggets);
        var actual = measured;
        check.accept(!tasks.terminalBusy() && ProductionQueue.get().isEmpty() && actual.stored > 0
                        && actual.left == 0 && actual.bag + actual.stored == COUNT && local == actual.bag
                        && actual.hotbar && hotbar(mc.thePlayer) && actual.cursor && mc.thePlayer.inventory.getItemStack() == null
                        && actual.filler == 25 * 64 && actual.rejected == 0
                        && tasks.getLastNotice().contains(destination + " ×" + actual.stored),
                "Order delivered once, original hotbar intact, higher priority fetch-only chest untouched. "
                        + destination + " " + actual + " client=" + local + " " + tasks.getLastNotice());
        return true;
    }

    private static ItemStack marked(int index) {
        return new ItemStack(Blocks.cobblestone, 64).setStackDisplayName("Keep " + index);
    }

    private static boolean hotbar(EntityPlayer player) {
        for (int i = 0; i < 9; i++)
            if (!ItemStack.areItemStacksEqual(marked(i), player.inventory.mainInventory[i])) return false;
        return true;
    }

    private static int count(IInventory inventory, ItemKey key) {
        int total = 0;
        for (int i = 0; i < inventory.getSizeInventory(); i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack != null && (key == null || ItemKeyAdapter.stackMatches(stack, key))) total += stack.stackSize;
        }
        return total;
    }

    private void prepare() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        GtE2EScenario.resetTestChest(world, destination);
        GtE2EScenario.resetTestChest(world, protectedChest);
        for (int i = 0; i < 36; i++) player.inventory.setInventorySlotContents(i, i < 9 ? marked(i)
                : i < 11 ? new ItemStack(Items.gold_ingot, 64) : new ItemStack(Items.flint, 64));
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
    }

    private void measure() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        var box = (IInventory) world.getTileEntity(destination.x, destination.y, destination.z);
        var second = (IInventory) world.getTileEntity(protectedChest.x, protectedChest.y, protectedChest.z);
        ItemKey flint = ItemKeyAdapter.fromStack(new ItemStack(Items.flint));
        measured = new Receipt(count(player.inventory, nuggets), count(box, nuggets),
                count(player.inventory, ingot) + count(box, ingot), count(player.inventory, flint) + count(box, flint),
                count(second, null), hotbar(player), player.inventory.getItemStack() == null);
    }
}
