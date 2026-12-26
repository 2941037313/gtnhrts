package com.gtnhrts.dev;

import com.gtnhrts.RtsConfig;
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
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** Exercise partial dispatches and two kinds of stale inventory prediction on a real GT machine. */
final class MachineRefillE2E {
    private enum Trial { REFILL, PICKUP_CORRECTION, SILENT_DELIVERY }
    private final Trial trial;
    private final boolean assembler;
    private boolean stale, sawReturn, sawMissingRod;
    private int savedCooldown = -1;
    private final ItemKey input, output;
    private final int carriedAtStart, requested;
    private BlockPos3 machine, chest;
    private int readyAt, idle;
    private boolean scanned;
    private volatile boolean ordered;
    private volatile String error;
    private volatile Sample sample;
    // Accessed on the integrated server only.
    private int lastWindow, machineVisits, chestVisits;
    private boolean removed, firstLoad, refreshed, toppedUp;

    private record Sample(int inChest, int carried, int received, int visits, int chestVisits,
                          boolean removed, boolean firstLoad, boolean toppedUp, boolean cursorEmpty, boolean closed) {}

    MachineRefillE2E(boolean assembler, boolean resync) {
        this(assembler, resync ? Trial.PICKUP_CORRECTION : Trial.REFILL);
    }

    private MachineRefillE2E(boolean assembler, Trial trial) {
        this.assembler = assembler;
        this.trial = trial;
        input = invar(assembler ? OrePrefixes.stick : OrePrefixes.ingot);
        output = invar(assembler ? OrePrefixes.frameGt : OrePrefixes.stick);
        carriedAtStart = assembler ? 4 : 2;
        requested = assembler ? 1 : 2;
    }

    boolean inCursorSuite() {
        return trial != Trial.REFILL;
    }

    MachineRefillE2E nextScenario() {
        if (trial != Trial.PICKUP_CORRECTION) return null;
        // Rebuild at the same coordinates even if the player moved. A second assembler or
        // spare chest in the scanner's range could make the next order use the wrong one.
        var next = new MachineRefillE2E(true, Trial.SILENT_DELIVERY);
        next.machine = machine;
        next.chest = chest;
        return next;
    }

    private static ItemKey invar(OrePrefixes form) {
        return ItemKeyAdapter.fromStack(GTOreDictUnificator.get(form, Materials.Invar, 1));
    }

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var tasks = TaskManager.get();
        if (savedCooldown >= 0 && (sawReturn || !tasks.terminalBusy() || tick > 2400 || error != null)) {
            RtsConfig.clickCooldownTicks = savedCooldown;
            savedCooldown = -1;
        }
        if (error != null) throw new IllegalStateException(error);
        if (tick > 2400) throw new IllegalStateException("Machine refill timed out " + sample + " " + tasks.getLastNotice());
        var recipes = InGameRecipeSource.get();
        if (readyAt == 0) {
            if (machine == null) {
                var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                machine = feet.offset(assembler ? -2 : 2, 0, 0);
                chest = feet.offset(0, 0, 2);
            }
            server.add(this::prepare);
            recipes.triggerAsyncWarmup();
            readyAt = tick + 50;
            return false;
        }
        server.add(this::observe);
        if (tick < readyAt || sample == null) return false;
        if (!scanned) {
            if (!recipes.isIndexed()) return false;
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING));
            scanned = tasks.startStorageIndex(false);
            check.accept(scanned, trial + " - Inspect the chest with 16 spare inputs");
            return !scanned;
        }
        if (!ordered) {
            if (tasks.terminalBusy()) return false;
            String id = assembler ? "gt.recipe.assembler" : "gt.recipe.lathe";
            var recipe = recipes.enabledProductionRecipes(output).stream()
                    .filter(r -> id.equals(r.machineId) && r.primaryOutputCount == 1
                            && r.inputs.stream().anyMatch(i -> i.accepts(input)))
                    .findFirst().orElseThrow(() -> new IllegalStateException("No recipe for " + output + " on " + id));
            Sample before = sample;
            boolean ready = count(mc.thePlayer, input) == carriedAtStart && before.carried == carriedAtStart
                    && count(mc.thePlayer, output) == 0 && before.received == 0 && before.inChest == 16;
            check.accept(ready, "All " + carriedAtStart + " inputs and no leftover output before ordering " + before);
            if (!ready) return true;
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(output, ItemKeyAdapter.toStack(output),
                    requested, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            ordered = tasks.startQueueEntry(row);
            check.accept(ordered, "Order " + requested + " " + output + " on " + id);
            return !ordered;
        }
        var job = tasks.getActiveJob();
        if (inCursorSuite() && job != null) {
            var player = mc.thePlayer;
            var bag = player.inventory.mainInventory;
            // Same four rods on both sides. Only the local view has them all in one stack.
            if (!stale && player.openContainer != null && player.openContainer.windowId > 0
                    && !(player.openContainer instanceof ContainerChest) && bag[11] != null && bag[12] != null
                    && bag[11].stackSize == 3 && bag[12].stackSize == 1
                    && ItemKeyAdapter.stackMatches(bag[11], input) && ItemKeyAdapter.stackMatches(bag[12], input)) {
                bag[11] = ItemKeyAdapter.toStack(input, 4);
                bag[12] = null;
                if (trial == Trial.PICKUP_CORRECTION) {
                    savedCooldown = RtsConfig.clickCooldownTicks;
                    RtsConfig.clickCooldownTicks = 5; // allow the fixture to correct the pickup before placement
                }
                stale = true;
            }
            ItemStack held = player.inventory.getItemStack();
            sawReturn |= job.isReturningCursor() && held != null && held.stackSize == 3
                    && ItemKeyAdapter.stackMatches(held, input);
            Sample observed = sample;
            if (trial == Trial.SILENT_DELIVERY && stale && !sawMissingRod && observed.firstLoad
                    && !observed.toppedUp && observed.carried == 1 && observed.cursorEmpty
                    && held == null && count(player, input) == 0) {
                sawMissingRod = true;
                check.accept(true, "Server sees 3 rods in the machine and 1 in the bag while the client sees none left");
            }
        }
        if (job != null && job.isPausedOrSuspended()) {
            check.accept(false, "Machine order interrupted " + job.getFailureReason() + " " + sample);
            return true;
        }
        if (tasks.terminalBusy()) {
            idle = 0;
            return false;
        }
        if (++idle < 20) return false;
        Sample actual = sample;
        if (inCursorSuite() && (!actual.closed || HeadlessContainerHelper.isServerContainerOpen(mc))) return false;
        if (trial == Trial.SILENT_DELIVERY) {
            check.accept(sawMissingRod && actual.toppedUp && actual.visits == 1 && actual.inChest == 16,
                    "Silent delivery reached 4 rods in the same window without using spares " + actual);
        } else if (trial == Trial.PICKUP_CORRECTION) {
            check.accept(stale && sawReturn && actual.inChest == 16,
                    "Three rods on cursor after server correction, no extra withdrawal " + actual);
        } else {
            check.accept(actual.removed && actual.firstLoad, assembler
                    ? "The single rod stayed in the assembler for the refill"
                    : "The lathe started the first batch before fetching more");
            int missing = carriedAtStart - 1;
            check.accept(actual.visits >= 2 && actual.chestVisits >= 2 && actual.inChest == 16 - missing,
                    "Revisited the same machine with exactly " + missing + " more inputs " + actual);
        }
        check.accept(actual.carried == 0 && actual.received == requested && count(mc.thePlayer, input) == 0
                && count(mc.thePlayer, output) == requested, "Both inventories received exactly " + requested + " outputs");
        check.accept(actual.cursorEmpty && mc.thePlayer.inventory.getItemStack() == null, "Both cursors empty");
        return true;
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            if (inCursorSuite() && (player.openContainer != player.inventoryContainer
                    || player.inventory.getItemStack() != null))
                throw new IllegalStateException("Previous order left an open window or held item");
            var item = assembler ? ItemList.Machine_LV_Assembler : ItemList.Machine_LV_Lathe;
            if (!GtE2EScenario.placeGtMachine(world, player, machine, item.get(1))) {
                throw new IllegalStateException("Could not place " + item);
            }
            // The reduced GT5U dev mod set registers a circuit-4 recipe with no item and no output.
            // Enable this test assembler only after four actual rods reach the input.
            if (assembler) {
                ((IGregTechTileEntity) world.getTileEntity(machine.x, machine.y, machine.z)).disableWorking();
            }
            player.inventory.clearInventory(null, -1);
            player.inventory.setInventorySlotContents(11, ItemKeyAdapter.toStack(input, inCursorSuite() ? 3 : carriedAtStart));
            if (inCursorSuite()) player.inventory.setInventorySlotContents(12, ItemKeyAdapter.toStack(input, 1));
            player.inventoryContainer.detectAndSendChanges();
            world.setBlock(chest.x, chest.y, chest.z, Blocks.chest);
            var box = (IInventory) world.getTileEntity(chest.x, chest.y, chest.z);
            box.setInventorySlotContents(2, ItemKeyAdapter.toStack(input, 16));
            box.markDirty();
        } catch (RuntimeException | LinkageError e) {
            error = "Machine setup failed " + e;
        }
    }

    private void observe() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            var tile = (IGregTechTileEntity) world.getTileEntity(machine.x, machine.y, machine.z);
            if (tile.getStoredEU() < tile.getEUCapacity() / 2) {
                tile.increaseStoredEnergyUnits(tile.getEUCapacity() - tile.getStoredEU(), true);
            }
            var stack = ((IInventory) world.getTileEntity(chest.x, chest.y, chest.z)).getStackInSlot(2);
            int balance = stack != null && ItemKeyAdapter.stackMatches(stack, input) ? stack.stackSize : 0;
            var open = player.openContainer;
            if (open.windowId != lastWindow && open != player.inventoryContainer) {
                if (open instanceof ContainerChest) {
                    chestVisits++;
                } else if (ordered) {
                    machineVisits++;
                    // Simulate a concurrent server-side inventory change after dispatch, before the first click.
                    var carried = player.inventory.getStackInSlot(11);
                    if (trial == Trial.REFILL && machineVisits == 1 && carried != null && carried.stackSize == carriedAtStart
                            && ItemKeyAdapter.stackMatches(carried, input)) {
                        player.inventory.decrStackSize(11, carriedAtStart - 1);
                        player.inventory.markDirty();
                        open.detectAndSendChanges();
                        player.inventoryContainer.detectAndSendChanges();
                        removed = true;
                    }
                }
            }
            lastWindow = open.windowId;
            // ModularUI can acknowledge PICKUP without comparing the stack. Exercise
            // a real full-window correction between pickup and delivery to the machine.
            if (trial == Trial.PICKUP_CORRECTION && !refreshed && machineVisits > 0 && player.inventory.getItemStack() != null
                    && player.inventory.getItemStack().stackSize == 3
                    && ItemKeyAdapter.stackMatches(player.inventory.getItemStack(), input)) {
                ((EntityPlayerMP) player).sendContainerToPlayer(open);
                refreshed = true;
            }
            int carried = count(player, input);
            boolean cursorEmpty = player.inventory.getItemStack() == null;
            if (trial == Trial.SILENT_DELIVERY && (balance != 16 || machineVisits > 1))
                throw new IllegalStateException("Silent delivery used spares or reopened the machine: "
                        + balance + " spare rods, " + machineVisits + " visits");
            if (assembler && !tile.isAllowedToWork()) {
                var gt = (MTEBasicMachine) tile.getMetaTileEntity();
                int rods = 0;
                for (int i = 0; i < gt.getSizeInventory(); i++) {
                    ItemStack item = gt.getStackInSlot(i);
                    if (item != null && ItemKeyAdapter.stackMatches(item, input)) rods += item.stackSize;
                }
                if (trial == Trial.SILENT_DELIVERY) {
                    // Observe the real deficit before enabling GT. Do not send packets or move
                    // items here: only the live execution code can discover and deliver rod #4.
                    firstLoad |= rods == 3 && carried == 1 && cursorEmpty;
                    toppedUp |= firstLoad && rods == 4 && carried == 0 && cursorEmpty;
                } else firstLoad |= removed && balance == 16 && rods == 1;
                if (rods == carriedAtStart) tile.enableWorking();
            } else if (!assembler) {
                firstLoad |= removed && balance == 16 && tile.isActive();
            }
            sample = new Sample(balance, carried, count(player, output), machineVisits, chestVisits,
                    removed, firstLoad, toppedUp, cursorEmpty, open == player.inventoryContainer);
        } catch (RuntimeException | LinkageError e) {
            error = "Machine observation failed " + e;
        }
    }

    private static int count(EntityPlayer player, ItemKey key) {
        int total = 0;
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) total += stack.stackSize;
        }
        return total;
    }
}
