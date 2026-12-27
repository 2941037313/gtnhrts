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
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Test only in an isolated development world. Check both the GT slot and the actual player inventory. */
final class SteelRodCheck {
    private static final int COST = 72;
    private enum Case {
        EXACT(0, 144), CELL(0, 152), TANK(8, 144), BULK(0, 8000), PAUSE(0, 8000),
        CREDIT(8, 8000), MIXED(8, 144), INSTALLED(8, 144),
        MOUNTED(8, 32_000), BORROWED(0, 8000);
        final int initial, carried;
        Case(int initial, int carried) { this.initial = initial; this.carried = carried; }
    }
    private record Receipt(int rods, int mold, int liquid, int tank, boolean clear, boolean stopped, boolean hotbarIntact) {}
    private enum LoanStep { IN_CHEST, TAKEN, CASTING, RECOVERED, RETURNED }
    private record Loan(int source, int preferred, LoanStep step, boolean misdirected) {}
    private BlockPos3 source, preferred;
    private volatile Loan loan;
    private Runnable restoreLoanSettings;
    private int indexedIdleTicks;
    private BlockPos3 pos;
    private ItemKey rod, mold;
    private int readyAt, started, finished;
    private int pauseRequest, paused;
    private boolean continued;
    private volatile Case trial = Case.EXACT;
    private volatile String setup;
    private volatile Receipt serverState;
    private volatile boolean inputIntact;
    private volatile boolean moldDisturbed, stoppedDuringFinalCycle, resumedEmpty, resumedTooSoon;
    private static final String STAMP = "gtnhrtsE2eRodMold";

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        boolean done = true;
        try {
            done = advance(mc, tick, server, check);
            return done;
        } finally {
            if (done && restoreLoanSettings != null) restoreLoanSettings.run();
        }
    }

    private boolean advance(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        if (readyAt == 0) {
            if (trial == Case.BORROWED) {
                source = pos.offset(-2, 0, -2);
                preferred = pos.offset(-2, 0, 2);
            } else if (pos == null) pos = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(2, 0, 0);
            server.accept(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            readyAt = tick + 60;
            return false;
        }
        if (tick < readyAt) return false;
        if (!"ready".equals(setup)) {
            check.accept(false, trial + " solidifier setup failed " + setup);
            return true;
        }
        var tasks = TaskManager.get();
        if (started == 0) {
            if (trial == Case.BORROWED) {
                if (restoreLoanSettings == null) {
                    boolean scanning = indexLoanChests(tasks);
                    check.accept(scanning, "Inspect the lending chest and a higher-priority empty chest");
                    return !scanning;
                }
                indexedIdleTicks = tasks.terminalBusy() ? 0 : indexedIdleTicks + 1;
                if (indexedIdleTicks < 8 && tick < readyAt + 400) {
                    sample(server);
                    return false;
                }
                boolean ready = !tasks.terminalBusy() && loanReady(mc);
                check.accept(ready, "Exactly one indexed rod mold, in the writable lending chest. "
                        + loan + ", " + serverState + ", preferred free slots="
                        + StationRegistry.get().getKnownFreeSlots(preferred) + ", " + tasks.getLastNotice());
                if (!ready) return true;
            }
            var book = InGameRecipeSource.get();
            if (!book.isIndexed() && tick < readyAt + 600) return false;
            StationRegistry.get().scanAroundPlayer();
            var output = GTOreDictUnificator.get(OrePrefixes.stick, Materials.Steel, 1L);
            rod = ItemKeyAdapter.fromStack(output);
            mold = ItemKeyAdapter.fromStack(ItemList.Shape_Mold_Rod.get(1));
            var recipe = book.enabledProductionRecipes(rod).stream()
                    .filter(r -> "gt.recipe.fluidsolidifier".equals(r.machineId) && r.primaryOutputCount == 1
                            && r.inputs.stream().anyMatch(i -> i.count == COST && i.alternatives.stream().anyMatch(
                                    k -> k.isFluid() && k.getFluidName().equals(Materials.Steel.getMolten(1).getFluid().getName()))))
                    .findFirst().orElse(null);
            check.accept(recipe != null, trial + " steel rod in HV solidifier uses 72 L and a reusable rod mold");
            if (recipe == null) return true;
            int row = ProductionQueue.get().addWithPinnedRecipe(rod, output, 2, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            started = tick;
            boolean ok = tasks.startQueueEntry(row);
            check.accept(ok, trial + " order two steel rods, initial=" + trial.initial + " L, carried=" + trial.carried + " L");
            return !ok;
        }
        if (trial == Case.BORROWED || trial == Case.MOUNTED || tick % (trial == Case.PAUSE ? 4 : 20) == 0) {
            sample(server);
        }
        if (trial == Case.PAUSE && !continued) {
            var reading = serverState;
            if (pauseRequest == 0 && reading != null && !reading.stopped && reading.mold == 0
                    && reading.tank == trial.carried - COST) {
                pauseRequest = tick;
                boolean blocked = !HeadlessContainerHelper.beginPlayerUse(mc);
                if (!blocked) HeadlessContainerHelper.endPlayerUse();
                check.accept(blocked, "Using an item cannot interrupt mold collection or start a manual-window delay");
                if (!blocked) return true;
                String notice = tasks.togglePauseOrStopFromHotkey();
                boolean guarded = !tasks.hasPausedOrSuspendedJob();
                check.accept(guarded, "F6 while the first cycle is active waits for mold collection: " + notice);
                if (!guarded) return true;
            }
            if (pauseRequest > 0 && tasks.hasPausedOrSuspendedJob()) {
                if (paused == 0) paused = tick;
                // Wait beyond a full additional cycle. An unguarded mold would consume another 72 L.
                if (tick < paused + 130) return false;
                boolean safe = reading != null && reading.clear && reading.mold == 1 && reading.stopped
                        && reading.tank == trial.carried - 2 * COST && inputIntact;
                check.accept(safe, "F6 leaves mold in inventory and cannot cast a third rod while paused: " + reading);
                if (!safe) return true;
                continued = tasks.resumeInterruptedJob();
                check.accept(continued, "Resume to collect rods and reclaim the balance");
                if (!continued) return true;
            } else if (tick >= started + 430) {
                check.accept(false, "Did not reach a safe pause: requested=" + pauseRequest + ", " + reading);
                return true;
            } else return false;
        }
        if (tasks.terminalBusy() && tick < started + 600) return false;
        if (finished == 0) {
            finished = tick;
            sample(server);
            return false;
        }
        if (tick < finished + 12) return false;
        var measured = serverState;
        var local = receipt(mc.thePlayer, 0, true);
        int expected = trial.initial + trial.carried + (trial == Case.MIXED ? COST : 0) - 2 * COST;
        int expectedTank = trial == Case.CREDIT || trial == Case.MOUNTED ? 0 : trial.initial;
        int bagMolds = trial == Case.BORROWED ? 0 : 1;
        boolean valid = !tasks.terminalBusy() && ProductionQueue.get().isEmpty() && measured != null
                && measured.rods == 2 && measured.mold == bagMolds && measured.stopped && measured.clear && inputIntact
                && measured.tank == expectedTank && measured.liquid == expected - expectedTank
                && local.rods == measured.rods && local.mold == bagMolds && local.liquid == measured.liquid && local.clear;
        if (trial == Case.MOUNTED) {
            check.accept(measured != null && measured.hotbarIntact && local.hotbarIntact,
                    "All nine original hotbar stacks restored on both sides, one free main slot at start");
            boolean restored = stoppedDuringFinalCycle && resumedEmpty && !moldDisturbed && !resumedTooSoon;
            check.accept(restored, "One free slot: server saw the final cycle complete with the switch off and the stamped mold in place. "
                    + "Stopped=" + stoppedDuringFinalCycle + ", restored empty=" + resumedEmpty
                    + ", early=" + resumedTooSoon + ", mold disturbed=" + moldDisturbed);
            valid &= restored;
        }
        if (trial == Case.BORROWED) {
            var result = loan;
            boolean returned = result != null && result.step == LoanStep.RETURNED && result.source == 1
                    && result.preferred == 0 && !result.misdirected;
            check.accept(returned, "Server observed withdrawal, casting, pickup and return to original chest. " + result);
            valid &= returned;
        }
        check.accept(valid, trial + " two rods, rod mold, exactly " + expected + " L left and both cursors clear. "
                + measured + ", client=" + local + ", machine input correct=" + inputIntact + ", " + tasks.getLastNotice());
        if (!valid || trial == Case.BORROWED) return true;
        trial = Case.values()[trial.ordinal() + 1];
        setup = null;
        serverState = null;
        started = finished = readyAt = 0;
        return false;
    }

    private boolean indexLoanChests(TaskManager tasks) {
        var rules = StorageAccessConfig.get();
        var sourceMode = rules.transferMode(source);
        var preferredMode = rules.transferMode(preferred);
        int sourceRank = rules.depositPriority(source), preferredRank = rules.depositPriority(preferred);
        boolean returns = RtsConfig.returnBorrowedTools;
        String list = RtsConfig.toolReturnList;
        restoreLoanSettings = () -> {
            RtsConfig.returnBorrowedTools = returns;
            RtsConfig.toolReturnList = list;
            rules.setStorageOptions(List.of(source), sourceMode, sourceRank);
            rules.setStorageOptions(List.of(preferred), preferredMode, preferredRank);
        };
        RtsConfig.returnBorrowedTools = true;
        RtsConfig.toolReturnList = "tools";
        if (!rules.setStorageOptions(List.of(source), StorageAccessConfig.TransferMode.DEFAULT, -42)
                || !rules.setStorageOptions(List.of(preferred), StorageAccessConfig.TransferMode.DEFAULT, 125)) return false;
        StationRegistry.get().invalidateStorageSnapshot(source);
        StationRegistry.get().invalidateStorageSnapshot(preferred);
        return tasks.startStorageIndex(false);
    }

    private boolean loanReady(Minecraft mc) {
        var registry = StationRegistry.get();
        var indexed = registry.getStorageContentsSnapshot();
        var rules = StorageAccessConfig.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var local = receipt(mc.thePlayer, 0, true);
        return loan != null && !loan.misdirected && loan.source == 1 && loan.preferred == 0 && loan.step == LoanStep.IN_CHEST
                && inputIntact && serverState != null && serverState.mold == 0 && serverState.tank == 0
                && serverState.liquid == trial.carried && serverState.rods == 0 && serverState.clear
                && local.mold == 0 && local.liquid == trial.carried && local.rods == 0 && local.clear
                && rules.isStorageReadable(source, feet) && registry.acceptsTerminalDeposit(source, feet)
                && registry.acceptsTerminalDeposit(preferred, feet) && registry.getKnownFreeSlots(preferred) > 0
                && rules.depositPriority(source) < rules.depositPriority(preferred)
                && indexed.getOrDefault(source, Map.of()).getOrDefault(mold, 0) == 1
                && indexed.values().stream().mapToInt(stock -> stock.getOrDefault(mold, 0)).sum() == 1;
    }

    private static ItemStack hotbarStack(int slot) {
        return new ItemStack(net.minecraft.init.Blocks.cobblestone, 64).setStackDisplayName("Slot " + slot);
    }

    private Receipt receipt(net.minecraft.entity.player.EntityPlayer player, int tank, boolean stopped) {
        int rods = 0, molds = 0, liquid = 0;
        for (ItemStack s : player.inventory.mainInventory) {
            if (s == null) continue;
            if (ItemKeyAdapter.stackMatches(s, rod)) rods += s.stackSize;
            if (ItemKeyAdapter.stackMatches(s, mold)) molds += s.stackSize;
            var fluid = ItemKeyAdapter.getContainedFluid(s);
            if (fluid != null && fluid.isFluidEqual(Materials.Steel.getMolten(1))) liquid += fluid.amount * s.stackSize;
        }
        boolean intact = true;
        for (int i = 0; i < 9 && trial == Case.MOUNTED; i++)
            intact &= ItemStack.areItemStacksEqual(hotbarStack(i), player.inventory.mainInventory[i]);
        return new Receipt(rods, molds, liquid, tank, player.inventory.getItemStack() == null, stopped, intact);
    }

    private int chestMolds(BlockPos3 chest) {
        var world = DimensionManager.getWorld(0);
        if (!(world.getTileEntity(chest.x, chest.y, chest.z) instanceof IInventory box)) return -1;
        int count = 0;
        for (int slot = 0; slot < box.getSizeInventory(); slot++) {
            var stack = box.getStackInSlot(slot);
            if (stack != null && ItemKeyAdapter.stackMatches(stack, mold)) count += stack.stackSize;
        }
        return count;
    }

    private void observeLoan(Receipt bag, ItemStack input) {
        int lender = chestMolds(source), other = chestMolds(preferred);
        var previous = loan;
        var step = previous == null ? LoanStep.IN_CHEST : previous.step;
        // A final count of one alone cannot prove that the machine used the borrowed mold.
        if (lender == 0 && bag.clear) {
            if (step == LoanStep.IN_CHEST && bag.mold == 1 && input == null) step = LoanStep.TAKEN;
            if (step == LoanStep.TAKEN && !bag.stopped && bag.mold == 0 && input != null
                    && input.stackSize == 1 && ItemKeyAdapter.stackMatches(input, mold)) step = LoanStep.CASTING;
            if (step == LoanStep.CASTING && bag.mold == 1 && input == null) step = LoanStep.RECOVERED;
        } else if (step == LoanStep.RECOVERED && lender == 1 && bag.mold == 0 && input == null && bag.clear) {
            step = LoanStep.RETURNED;
        }
        loan = new Loan(lender, other, step, lender < 0 || other != 0 || previous != null && previous.misdirected);
    }

    private void sample(Consumer<Runnable> server) {
        // A final observation may still be queued when the client moves to the next test case.
        Case requested = trial;
        server.accept(() -> {
            if (requested == trial) observe(requested);
        });
    }

    private void observe(Case observed) {
        var world = DimensionManager.getWorld(0);
        var tile = (IGregTechTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
        tile.increaseStoredEnergyUnits(tile.getEUCapacity(), true);
        var machine = (MTEBasicMachine) tile.getMetaTileEntity();
        var fluid = machine.getFillableStack();
        var input = tile.getStackInSlot(machine.getInputSlot());
        inputIntact = observed == Case.INSTALLED || observed == Case.MOUNTED
                ? input != null && input.stackSize == 1 && ItemKeyAdapter.stackMatches(input, mold)
                : input == null;
        var bag = receipt((EntityPlayerMP) world.playerEntities.get(0), fluid == null ? 0
                : fluid.isFluidEqual(Materials.Steel.getMolten(1)) ? fluid.amount : -1, !tile.isActive());
        if (observed == Case.MOUNTED) {
            inputIntact &= input != null && input.hasTagCompound() && input.getTagCompound().getBoolean(STAMP);
            moldDisturbed |= !inputIntact || bag.mold != 1;
            int remaining = observed.initial + observed.carried - 2 * COST;
            if (!tile.isAllowedToWork() && tile.isActive() && bag.tank == remaining) stoppedDuringFinalCycle = true;
            if (stoppedDuringFinalCycle && tile.isAllowedToWork()) {
                resumedTooSoon |= !bag.stopped || bag.tank != 0 || bag.liquid != remaining || bag.rods != 2;
                resumedEmpty = inputIntact && tile.getStackInSlot(machine.getOutputSlot()) == null;
            }
        }
        if (observed == Case.BORROWED) {
            inputIntact &= tile.getStackInSlot(machine.getOutputSlot()) == null;
            observeLoan(bag, input);
        }
        serverState = bag;
    }

    private void prepare() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        if (trial == Case.EXACT && !GtE2EScenario.placeGtMachine(world, player, pos, ItemList.Machine_HV_FluidSolidifier.get(1))) {
            setup = "Missing HV fluid solidifier";
            return;
        }
        var tile = (IGregTechTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
        var machine = (MTEBasicMachine) tile.getMetaTileEntity();
        if (trial == Case.INSTALLED) tile.setInventorySlotContents(machine.getInputSlot(), ItemList.Shape_Mold_Rod.get(1));
        if (trial == Case.MOUNTED) {
            // Distinguish the installed tool from the planner's identical spare in the player's inventory.
            var installed = tile.getStackInSlot(machine.getInputSlot());
            if (installed == null || !ItemKeyAdapter.stackMatches(installed, mold)) {
                setup = "Missing resident mold";
                return;
            }
            if (!installed.hasTagCompound()) installed.setTagCompound(new net.minecraft.nbt.NBTTagCompound());
            installed.getTagCompound().setBoolean(STAMP, true);
            tile.markDirty();
        }
        machine.setFillableStack(trial.initial == 0 ? null : Materials.Steel.getMolten(trial.initial));
        world.markBlockForUpdate(pos.x, pos.y, pos.z);
        java.util.Arrays.fill(player.inventory.mainInventory, null);
        player.addPotionEffect(new net.minecraft.potion.PotionEffect(net.minecraft.potion.Potion.fireResistance.id, 3600));
        var cell = (trial == Case.MOUNTED ? ItemList.Large_Fluid_Cell_Aluminium : ItemList.Large_Fluid_Cell_Steel).get(1);
        if (!(cell.getItem() instanceof IFluidContainerItem carrier) || carrier.getCapacity(cell) < trial.carried
                || carrier.fill(cell, Materials.Steel.getMolten(trial.carried), true) != trial.carried) {
            setup = "Cannot prepare large GT cell with " + trial.carried + " L";
            return;
        }
        if (trial == Case.BORROWED) {
            // Move the previous trial's resident mold into the only lending chest before inspection.
            var installed = tile.getStackInSlot(machine.getInputSlot());
            if (installed == null || installed.stackSize != 1 || !ItemKeyAdapter.stackMatches(installed, mold)
                    || !installed.hasTagCompound() || !installed.getTagCompound().getBoolean(STAMP)) {
                setup = "Expected the previous trial's rod mold in the input slot";
                return;
            }
            tile.setInventorySlotContents(machine.getInputSlot(), null);
            var chest = GtE2EScenario.resetTestChest(world, source);
            installed.getTagCompound().removeTag(STAMP);
            if (installed.getTagCompound().hasNoTags()) installed.setTagCompound(null);
            chest.setInventorySlotContents(3, installed);
            chest.markDirty();
            GtE2EScenario.resetTestChest(world, preferred);
        } else player.inventory.setInventorySlotContents(10, ItemList.Shape_Mold_Rod.get(1));
        if (trial == Case.MIXED) {
            // The partial 72 L cell would strand a 64 L tail if used before the exact pair.
            var small = ItemList.Large_Fluid_Cell_Steel.get(1);
            if (carrier.fill(small, Materials.Steel.getMolten(COST), true) != COST) {
                setup = "Missing 72 L partial cell";
                return;
            }
            player.inventory.setInventorySlotContents(9, small);
        }
        player.inventory.setInventorySlotContents(11, cell);
        if (trial == Case.MOUNTED) {
            // 只给两根钢杆保留一个背包格，常驻模具不能被拔下来再放回。
            for (int i = 0; i < player.inventory.mainInventory.length; ++i) {
                if (i < 9) player.inventory.setInventorySlotContents(i, hotbarStack(i));
                else if (i != 9 && player.inventory.mainInventory[i] == null)
                    player.inventory.setInventorySlotContents(i, new ItemStack(net.minecraft.init.Blocks.cobblestone, 64));
            }
        }
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
        if (trial == Case.BORROWED) observe(trial);
        setup = "ready";
    }
}
