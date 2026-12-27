package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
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
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Isolated development world. A working extractor and spare ingots must lose to the full steel cell. */
final class TinRotorCheck {
    private static final int FULL = 8000, COST = 612, INGOTS = 8;
    private static final String SOLIDIFIER = "gt.recipe.fluidsolidifier", EXTRACTOR = "gt.recipe.fluidextractor";
    private static final String WORKBENCH = "vanilla:crafting_table";
    private record Bag(int rotors, int pumps, int molds, int ingots, int steelCells, int tinInSteelCell,
                       int emptyUniversalCells, boolean cursorClear) {}
    private record MoldReturn(int tank, int inSteelCell) {}
    private record Receipt(Bag bag, int tank, boolean emptyAndStopped, boolean extractorUsed,
                           boolean opened, MoldReturn returnedWhileActive, boolean sawRotor) {}
    private final boolean pump;
    private BlockPos3 solidifier, extractor, table;
    private ItemKey rotor, mold, ingot, tin, pumpKey;
    private int readyAt, started, finished;
    private boolean sawPlan, unexpectedPlan, extractorUsed, receiptRequested;
    private boolean opened, sawRotor;
    private MoldReturn returnedWhileActive;
    private volatile String setup;
    private volatile Receipt measured;

    TinRotorCheck(boolean pump) { this.pump = pump; }

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        if (readyAt == 0) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            solidifier = feet.offset(2, 0, 0);
            extractor = feet.offset(-2, 0, 0);
            table = feet.offset(0, 0, -2);
            server.accept(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            readyAt = tick + 60;
            return false;
        }
        if (tick < readyAt) return false;
        if (!"ready".equals(setup)) {
            check.accept(false, "Tin rotor setup failed: " + setup);
            return true;
        }
        var tasks = TaskManager.get();
        if (started == 0) {
            var book = InGameRecipeSource.get();
            if (!book.isIndexed() && tick < readyAt + 600) return false;
            StationRegistry.get().scanAroundPlayer();
            var stations = StationRegistry.get().getStations();
            var output = GTOreDictUnificator.get(OrePrefixes.rotor, Materials.Tin, 1);
            rotor = ItemKeyAdapter.fromStack(output);
            var product = pump ? ItemList.Electric_Pump_LV.get(1) : output;
            if (pump) pumpKey = ItemKeyAdapter.fromStack(product);
            mold = ItemKeyAdapter.fromStack(ItemList.Shape_Mold_Rotor.get(1));
            ingot = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 1));
            tin = ItemKeyAdapter.fromFluid(Materials.Tin.getMolten(1));
            if (rotor == null || mold == null || ingot == null || tin == null || (pump && pumpKey == null)) {
                check.accept(false, "Missing GT tin rotor, mold, ingot, molten tin or requested pump");
                return true;
            }
            var recipe = book.enabledProductionRecipes(rotor).stream()
                    .filter(r -> SOLIDIFIER.equals(r.machineId) && r.primaryOutputCount == 1
                            && r.inputs.stream().anyMatch(i -> i.nonConsumed && i.accepts(mold))
                            && r.inputs.stream().anyMatch(i -> i.count == COST && i.accepts(tin)))
                    .findFirst().orElse(null);
            boolean extraction = book.enabledProductionRecipes(tin).stream().anyMatch(r ->
                    EXTRACTOR.equals(r.machineId) && r.inputs.stream().anyMatch(i -> !i.nonConsumed && i.accepts(ingot)));
            boolean available = stations.stream().anyMatch(s -> solidifier.equals(s.pos) && SOLIDIFIER.equals(s.machineId))
                    && stations.stream().anyMatch(s -> extractor.equals(s.pos) && EXTRACTOR.equals(s.machineId));
            var target = pump ? book.enabledProductionRecipes(pumpKey).stream()
                    .filter(r -> WORKBENCH.equals(r.machineId) && r.primaryOutputCount == 1
                            && r.inputs.stream().anyMatch(i -> !i.nonConsumed && i.count == 1 && i.accepts(rotor)))
                    .findFirst().orElse(null) : recipe;
            var initial = bag(mc.thePlayer);
            boolean valid = recipe != null && target != null && extraction && available
                    && initial.equals(new Bag(0, 0, 1, INGOTS, 1, FULL, pump ? INGOTS : 0, true));
            check.accept(valid, "Tin rotor 612 L recipe=" + (recipe != null) + ", ingot extraction=" + extraction
                    + ", both HV stations=" + available + (pump ? ", indexed LV pump with tin rotor=" + (target != null) : "")
                    + ", initial=" + initial);
            if (!valid) return true;
            var queue = ProductionQueue.get();
            int row = queue.addWithPinnedRecipe(pump ? pumpKey : rotor, product, 1, PinnedRecipeSpec.encodeIndexedChoice(target));
            if (pump) queue.getEntries().get(row).setRoutePin(rotor, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            started = tick;
            boolean ok = tasks.startQueueEntry(row);
            check.accept(ok, "Request one " + (pump ? "LV pump with a solidified tin rotor" : "solidified tin rotor")
                    + " with an 8000 L steel cell and spare tin ingots");
            return !ok;
        }
        var job = tasks.getActiveJob();
        if (job != null) {
            var stages = job.getPlan().stages;
            sawPlan = true;
            if (stages.size() != (pump ? 2 : 1) || !SOLIDIFIER.equals(stages.get(0).recipe.machineId)
                    || !rotor.equals(stages.get(0).recipe.primaryOutput) || stages.get(0).expectedOutputCount != 1
                    || stages.get(0).consumedInputs.getOrDefault(tin, 0) != COST
                    || (pump && (!WORKBENCH.equals(stages.get(1).recipe.machineId)
                            || !pumpKey.equals(stages.get(1).recipe.primaryOutput) || stages.get(1).expectedOutputCount != 1
                            || stages.get(1).consumedInputs.getOrDefault(rotor, 0) != 1))) unexpectedPlan = true;
        }
        if (finished == 0) {
            if (tasks.terminalBusy() && tick < started + (pump ? 1800 : 1200)) {
                server.accept(() -> observe(false));
                return false;
            }
            finished = tick;
        }
        if (!receiptRequested && tick >= finished + 8) {
            receiptRequested = true;
            server.accept(() -> observe(true));
        }
        if (measured == null && tick < finished + 100) return false;
        var result = measured;
        var local = bag(mc.thePlayer);
        check.accept(sawPlan && !unexpectedPlan && result != null && !result.extractorUsed && result.sawRotor,
                "Cast one rotor from 612 L" + (pump ? " and consume it in one LV pump" : "")
                        + ". No ingot extraction. Observed plan="
                        + sawPlan + ", unexpected stage=" + unexpectedPlan + ", server=" + result);
        check.accept(result != null && result.opened && result.returnedWhileActive != null,
                "Server saw solidifier open, then mold back in bag with 7388 L remaining, active and output empty: "
                        + (result == null ? "no receipt" : result.returnedWhileActive));
        var expected = new Bag(pump ? 0 : 1, pump ? 1 : 0, 1, INGOTS, 1, FULL - COST, pump ? INGOTS : 0, true);
        check.accept(!tasks.terminalBusy() && ProductionQueue.get().isEmpty() && result != null
                        && result.emptyAndStopped && result.tank == 0 && expected.equals(result.bag) && expected.equals(local),
                (pump ? "One LV pump, no loose rotor" : "One tin rotor")
                        + ", mold returned, all ingots intact, 7388 L in the steel cell, machines and cursors clear. "
                        + result + ", client=" + local + ", " + tasks.getLastNotice());
        return true;
    }

    private Bag bag(EntityPlayer player) {
        int rotors = 0, pumps = 0, molds = 0, ingots = 0, cells = 0, liquid = 0, empties = 0;
        ItemStack steel = ItemList.Large_Fluid_Cell_Steel.get(1);
        ItemStack universal = pump ? ItemList.Cell_Universal_Fluid.get(1) : null;
        for (var stack : player.inventory.mainInventory) {
            if (stack == null || stack.stackSize <= 0) continue;
            if (ItemKeyAdapter.stackMatches(stack, rotor)) rotors += stack.stackSize;
            if (pump && ItemKeyAdapter.stackMatches(stack, pumpKey)) pumps += stack.stackSize;
            if (universal != null && universal.isItemEqual(stack)
                    && volume(ItemKeyAdapter.getContainedFluid(stack)) == 0) empties += stack.stackSize;
            if (ItemKeyAdapter.stackMatches(stack, mold)) molds += stack.stackSize;
            if (ItemKeyAdapter.stackMatches(stack, ingot)) ingots += stack.stackSize;
            if (!steel.isItemEqual(stack)) continue;
            cells += stack.stackSize;
            var content = ItemKeyAdapter.getContainedFluid(stack);
            if (content != null && content.isFluidEqual(Materials.Tin.getMolten(1))) liquid += content.amount * stack.stackSize;
        }
        return new Bag(rotors, pumps, molds, ingots, cells, liquid, empties, player.inventory.getItemStack() == null);
    }

    private static int volume(FluidStack fluid) { return fluid == null ? 0 : fluid.amount; }

    private void observe(boolean last) {
        var world = DimensionManager.getWorld(0);
        var casting = (IGregTechTileEntity) world.getTileEntity(solidifier.x, solidifier.y, solidifier.z);
        var melting = (IGregTechTileEntity) world.getTileEntity(extractor.x, extractor.y, extractor.z);
        casting.increaseStoredEnergyUnits(casting.getEUCapacity(), true);
        melting.increaseStoredEnergyUnits(melting.getEUCapacity(), true);
        var source = (MTEBasicMachine) melting.getMetaTileEntity();
        extractorUsed |= melting.isActive() || melting.getStackInSlot(source.getInputSlot()) != null
                || volume(source.getDrainableStack()) > 0;
        var machine = (MTEBasicMachine) casting.getMetaTileEntity();
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        var inventory = bag(player);
        var input = casting.getStackInSlot(machine.getInputSlot());
        var output = casting.getStackInSlot(machine.getOutputSlot());
        var fluid = machine.getFillableStack();
        opened |= player.openContainer != player.inventoryContainer && (input != null || casting.isActive());
        sawRotor |= inventory.rotors == 1;
        if (returnedWhileActive == null && opened && casting.isActive() && input == null && output == null
                && inventory.molds == 1 && inventory.cursorClear && inventory.rotors == 0
                && (fluid == null || fluid.isFluidEqual(Materials.Tin.getMolten(1)))
                && volume(fluid) + inventory.tinInSteelCell == FULL - COST) {
            returnedWhileActive = new MoldReturn(volume(fluid), inventory.tinInSteelCell);
        }
        if (!last) return;
        boolean clean = !casting.isActive() && input == null && output == null && volume(machine.getDrainableStack()) == 0;
        measured = new Receipt(inventory, volume(fluid), clean, extractorUsed, opened, returnedWhileActive, sawRotor);
    }

    private void prepare() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        if (!GtE2EScenario.placeGtMachine(world, player, solidifier, ItemList.Machine_HV_FluidSolidifier.get(1))
                || !GtE2EScenario.placeGtMachine(world, player, extractor, ItemList.Machine_HV_FluidExtractor.get(1))) {
            setup = "Could not place both HV machines";
            return;
        }
        var cell = ItemList.Large_Fluid_Cell_Steel.get(1);
        if (cell == null || !(cell.getItem() instanceof IFluidContainerItem carrier) || carrier.getCapacity(cell) != FULL
                || carrier.fill(cell, Materials.Tin.getMolten(FULL), true) != FULL) {
            setup = "Could not fill an 8000 L large steel fluid cell with molten tin";
            return;
        }
        java.util.Arrays.fill(player.inventory.mainInventory, null);
        player.inventory.setInventorySlotContents(10, ItemList.Shape_Mold_Rotor.get(1));
        player.inventory.setInventorySlotContents(11, cell);
        player.inventory.setInventorySlotContents(12, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, INGOTS));
        if (pump) {
            world.setBlock(table.x, table.y, table.z, Blocks.crafting_table, 0, 3);
            // GT's own SXO/dPw/OMW recipe. The rotor must be made, never seeded.
            player.inventory.setInventorySlotContents(13, ItemList.Electric_Motor_LV.get(1));
            player.inventory.setInventorySlotContents(14, GTOreDictUnificator.get(OrePrefixes.ring, Materials.Rubber, 2));
            player.inventory.setInventorySlotContents(15, GTOreDictUnificator.get(OrePrefixes.screw, Materials.Tin, 1));
            player.inventory.setInventorySlotContents(16, GTOreDictUnificator.get(OrePrefixes.cableGt01, Materials.Tin, 1));
            player.inventory.setInventorySlotContents(17, GTOreDictUnificator.get(OrePrefixes.pipeMedium, Materials.Bronze, 1));
            try {
                player.inventory.setInventorySlotContents(18, steelTool(GtCraftTools.Role.SCREWDRIVER));
                player.inventory.setInventorySlotContents(19, steelTool(GtCraftTools.Role.WRENCH));
            } catch (ReflectiveOperationException e) {
                setup = "Could not create GT workbench tools: " + e;
                return;
            }
            player.inventory.setInventorySlotContents(20, ItemList.Cell_Universal_Fluid.get(INGOTS));
        }
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
        setup = "ready";
    }

    // Avoid pulling GT's optional Forestry tool interfaces into the compile classpath.
    private static ItemStack steelTool(GtCraftTools.Role role) throws ReflectiveOperationException {
        var key = role.key();
        var item = Item.itemRegistry.getObject(key.registryId);
        if (item == null) throw new ReflectiveOperationException("Missing " + key.registryId);
        var create = item.getClass().getMethod("getToolWithStats", int.class, int.class,
                Materials.class, Materials.class, long[].class);
        return (ItemStack) create.invoke(item, key.meta, 1, Materials.Steel, Materials.Steel, null);
    }
}
