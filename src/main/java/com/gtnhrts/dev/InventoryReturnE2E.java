package com.gtnhrts.dev;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** One chest, no workbench. Interrupt a one-item withdrawal by pausing or occupying its destination. */
final class InventoryReturnE2E {
    enum Interrupt { PAUSE, OCCUPIED, RESYNC, PICKUP }
    private final Interrupt interruption;
    private int blockedSlot = -1;
    private boolean sawReturn;

    InventoryReturnE2E(Interrupt interruption) {
        this.interruption = interruption;
    }

    InventoryReturnE2E next() {
        var scenario = switch (interruption) {
            case OCCUPIED -> new InventoryReturnE2E(Interrupt.RESYNC);
            case RESYNC -> new InventoryReturnE2E(Interrupt.PICKUP);
            case PICKUP -> new InventoryReturnE2E(Interrupt.PAUSE);
            case PAUSE -> null;
        };
        if (scenario != null) scenario.chest = chest;
        return scenario;
    }

    private final ItemKey clay = ItemKeyAdapter.fromStack(new ItemStack(Blocks.clay));
    private final ItemKey coal = ItemKeyAdapter.fromStack(new ItemStack(Items.coal));
    private final ItemKey mortar = GtCraftTools.Role.MORTAR.key();
    private final ItemKey clayDust = dust(Materials.Clay), coalDust = dust(Materials.Coal);
    private int clayUnits, coalUnits;
    private BlockPos3 chest;
    private LiquidCommanderScreen screen;
    private int order, next, pausedAt = -1;
    private boolean scanned, submitted, sawChest, sawGrid, resumed;
    private volatile String failure;
    private volatile Receipt receipt;
    private boolean previousToolReturn;

    private record Receipt(int storedTools, int storedCoal, int tool, int clay, int coal, int clayDust, int coalDust,
                           boolean clear) {}

    private static ItemKey dust(Materials material) {
        return ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.dust, material, 1));
    }

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        // This scenario reuses the same carried mortar for a second order after an interrupted pickup.
        // OrderStorageE2E separately exercises automatic return to the lending chest.
        if (next == 0) {
            previousToolReturn = RtsConfig.returnBorrowedTools;
            RtsConfig.returnBorrowedTools = false;
        }
        boolean finished = true;
        try {
            finished = tickOrder(mc, tick, server, check);
            return finished;
        } finally {
            if (finished) RtsConfig.returnBorrowedTools = previousToolReturn;
        }
    }

    private boolean tickOrder(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var tasks = TaskManager.get();
        if (failure != null) throw new IllegalStateException(failure);
        if (tick > 1800) throw new IllegalStateException("Inventory order " + order + " " + tasks.getLastNotice() + " " + receipt);
        if (tick < next) return false;
        var source = InGameRecipeSource.get();
        if (next == 0) {
            if (chest == null) chest = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(0, 0, -2);
            server.add(this::prepare);
            source.triggerAsyncWarmup();
            next = tick + 50;
            return false;
        }
        if (!scanned) {
            if (!source.isIndexed()) return false;
            screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
            mc.displayGuiScreen(screen);
            scanned = tasks.startStorageIndex(false);
            check.accept(scanned, interruption + " - inspect chest containing mortar and stack of 48 coal");
            return !scanned;
        }
        if (!submitted) {
            if (tasks.terminalBusy()) return false;
            var item = order == 0 ? clay : coal;
            var output = order == 0 ? clayDust : coalDust;
            var recipes = source.enabledProductionRecipes(output);
            var recipe = recipes.stream().filter(r -> r.isCraftingRecipe() && r.inputs.size() == 2
                    && r.inputs.stream().anyMatch(i -> i.accepts(item)) && r.inputs.stream().anyMatch(i -> i.accepts(mortar)))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing mortar recipe " + output));
            if (order == 0) clayUnits = recipe.primaryOutputCount;
            else coalUnits = recipe.primaryOutputCount;
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(output, ItemKeyAdapter.toStack(output),
                    recipe.primaryOutputCount, PinnedRecipeSpec.encodeMenuChoice(recipe, null));
            submitted = tasks.startQueueEntry(row);
            check.accept(submitted, "Order " + order + " starts " + recipe.kind + " " + recipe.recipeId);
            return !submitted;
        }
        var player = mc.thePlayer;
        var cursor = player.inventory.getItemStack();
        var job = tasks.getActiveJob();
        sawChest |= player.openContainer instanceof ContainerChest;
        for (int i = 1; i <= 4; i++) sawGrid |= player.inventoryContainer.getSlot(i).getHasStack();
        sawReturn |= job != null && job.isReturningCursor();
        if (order == 1 && pausedAt < 0 && blockedSlot < 0 && job != null && player.openContainer instanceof ContainerChest
                && cursor != null && cursor.stackSize == 48 && ItemKeyAdapter.stackMatches(cursor, coal)) {
            if (interruption != Interrupt.PAUSE) {
                for (int i = 9; i < 36; i++) if (player.inventory.mainInventory[i] == null) {
                    blockedSlot = i;
                    if (interruption == Interrupt.RESYNC) {
                        // Only the client's prediction is stale. Vanilla processes one right-click,
                        // rejects its predicted slot, then sends the real inventory and 47 on the cursor.
                        player.inventory.mainInventory[i] = new ItemStack(Items.coal);
                        check.accept(true, "Stale local count in slot " + i + " before first placement");
                        return false;
                    }
                    // Simulate a competing pickup in the reserved empty slot on both sides.
                    player.inventory.mainInventory[i] = competingPickup();
                    server.add(this::occupySlot);
                    check.accept(true, (interruption == Interrupt.PICKUP ? "Picked up 64 coal into slot "
                            : "Occupied the planned slot ") + i + " with all 48 coal in flight");
                    return false;
                }
                throw new IllegalStateException("No empty slot for competing pickup");
            }
            pausedAt = tick;
            tasks.togglePauseOrStopFromHotkey();
            check.accept(job.isUserPaused() && !tasks.isProductionControlActive(), "Pause key stops while 48 coal are on the cursor");
            return false;
        }
        if (pausedAt >= 0 && !resumed) {
            if (tick - pausedAt < 32) return false;
            if (receipt == null) {
                server.add(this::measure);
                next = tick + 3;
                return false;
            }
            boolean ready = job != null && job.isUserPaused() && cursor == null && count(player, coal) == 1
                    && receipt.storedCoal == 47 && receipt.coal == 1 && receipt.coalDust == 0 && receipt.clear;
            check.accept(ready, "Only the pending split finished while paused. " + receipt + " cursor=" + cursor);
            if (!ready) return true;
            tasks.togglePauseOrStopFromHotkey();
            resumed = true;
            receipt = null;
            return false;
        }
        if (job != null && job.isUserPaused()) throw new IllegalStateException("Unexpected pause " + tasks.getLastNotice());
        if (tasks.terminalBusy()) return false;
        if (receipt == null) {
            server.add(this::measure);
            next = tick + 8;
            return false;
        }
        var actual = receipt;
        boolean pickedUp = interruption == Interrupt.PICKUP && order == 1;
        int expectedCoal = pickedUp ? 63 : 0;
        boolean ok = actual.storedTools == 0 && actual.tool == 1 && actual.storedCoal == (pickedUp ? 48 : 48 - order)
                && actual.clay == 0 && actual.coal == expectedCoal && actual.clayDust == clayUnits && actual.coalDust == coalUnits
                && actual.clear && cursor == null && mc.currentScreen == screen
                && (order == 0 || switch (interruption) {
                    case PAUSE -> resumed;
                    case OCCUPIED -> sawReturn && stickIntact(player);
                    case RESYNC -> sawReturn;
                    case PICKUP -> blockedSlot >= 0;
                })
                && count(player, mortar) == 1 && count(player, clayDust) == clayUnits && count(player, coalDust) == coalUnits
                && count(player, clay) == 0 && count(player, coal) == expectedCoal;
        check.accept(ok, "Order " + order + " server " + actual + " and matching client, empty cursor. " + tasks.getLastNotice());
        check.accept(sawChest && sawGrid, "Chest and inventory 2x2 grid both used behind the same screen");
        if (!ok || ++order == 2) return true;
        submitted = sawChest = sawGrid = false;
        receipt = null;
        next = tick + 8;
        return false;
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            if (player.openContainer != player.inventoryContainer || player.inventory.getItemStack() != null)
                throw new IllegalStateException("Previous order left an open window or held item");
            player.inventory.clearInventory(null, -1);
            player.inventory.mainInventory[10] = new ItemStack(Blocks.clay);
            player.inventoryContainer.detectAndSendChanges();
            var box = GtE2EScenario.resetTestChest(world, chest);
            // Access through the registered tool item. GT's tool class implements optional Forestry interfaces.
            var item = Item.itemRegistry.getObject(mortar.registryId);
            var create = item.getClass().getMethod("getToolWithStats", int.class, int.class,
                    Materials.class, Materials.class, long[].class);
            box.setInventorySlotContents(1, (ItemStack) create.invoke(item, mortar.meta, 1,
                    Materials.Steel, Materials.Steel, null));
            box.setInventorySlotContents(19, new ItemStack(Items.coal, 48));
            box.markDirty();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            failure = "Could not prepare inventory order " + e;
        }
    }

    private ItemStack competingPickup() {
        return interruption == Interrupt.PICKUP ? new ItemStack(Items.coal, 64) : new ItemStack(Items.stick);
    }

    private void occupySlot() {
        var player = (EntityPlayer) DimensionManager.getWorld(0).playerEntities.get(0);
        if (player.inventory.mainInventory[blockedSlot] != null) {
            failure = "Competing pickup would replace an occupied slot";
            return;
        }
        player.inventory.mainInventory[blockedSlot] = competingPickup();
        player.openContainer.detectAndSendChanges();
    }

    private boolean stickIntact(EntityPlayer player) {
        ItemStack stack = blockedSlot < 0 ? null : player.inventory.mainInventory[blockedSlot];
        return stack != null && stack.getItem() == Items.stick && stack.stackSize == 1;
    }

    private void measure() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            var box = (IInventory) world.getTileEntity(chest.x, chest.y, chest.z);
            int tools = 0, fuel = 0;
            for (int i = 0; i < box.getSizeInventory(); i++) {
                var stack = box.getStackInSlot(i);
                if (stack != null && ItemKeyAdapter.stackMatches(stack, mortar)) tools += stack.stackSize;
                if (stack != null && ItemKeyAdapter.stackMatches(stack, coal)) fuel += stack.stackSize;
            }
            if (interruption == Interrupt.OCCUPIED && blockedSlot >= 0 && !stickIntact(player))
                failure = "Server lost the competing pickup";
            receipt = new Receipt(tools, fuel, count(player, mortar), count(player, clay), count(player, coal),
                    count(player, clayDust), count(player, coalDust), player.inventory.getItemStack() == null);
        } catch (RuntimeException | LinkageError e) {
            failure = "Could not check chest and inventory " + e;
        }
    }

    private static int count(EntityPlayer player, ItemKey item) {
        int total = 0;
        for (ItemStack stack : player.inventory.mainInventory)
            if (stack != null && ItemKeyAdapter.stackMatches(stack, item)) total += stack.stackSize;
        return total;
    }
}
