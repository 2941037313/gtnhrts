package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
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
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Live regression for the insulated wire order in #64. Only runs in a new development world. */
final class AssemblerRemainderCheck {
    private static final int SENT = 2016, COST = 144;
    private static final String RUBBER = "molten.rubber";
    private ItemKey target;
    private volatile String setup;
    private boolean started;
    private final boolean autoOutput;

    private final boolean distant;
    private BlockPos3 west, east;
    private boolean visitedWest, visitedEast;
    private int idle;

    AssemblerRemainderCheck(String scenario) {
        autoOutput = "ui_assembler_chest_e2e".equalsIgnoreCase(scenario);
        distant = "ui_work_range_e2e".equalsIgnoreCase(scenario);
    }

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        var tasks = TaskManager.get();
        if (tick == 1) {
            var origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            east = origin.offset(distant ? 40 : 2, 0, 0);
            west = origin.offset(-40, 0, 0);
            if (distant) StorageAccessConfig.get().setWorkRadius(56);
            server.accept(() -> place(east));
        }
        if (tick < 60) return false;
        if (!started) {
            if (!"ready".equals(setup)) {
                check.accept(false, "Set up an LV assembler and a 32,000 L tank: " + setup);
                return true;
            }
            var index = InGameRecipeSource.get();
            if (!index.isIndexed() && tick < 600) return false;
            StationRegistry.get().scanAroundPlayer();
            ItemStack cable = GTOreDictUnificator.get(OrePrefixes.cableGt01, Materials.Copper, 1);
            target = ItemKeyAdapter.fromStack(cable);
            var recipe = index.enabledProductionRecipes(target).stream()
                    .filter(r -> r.machineId.equals("gt.recipe.assembler") && r.inputs.stream().anyMatch(i ->
                            i.count == COST && i.alternatives.stream().anyMatch(k -> k.isFluid() && RUBBER.equals(k.getFluidName()))))
                    .findFirst().orElse(null);
            check.accept(recipe != null && heldRubber(mc) == SENT,
                    "Copper cable recipe using 144 L rubber and a synchronized tank of 2,016 L");
            if (recipe == null || heldRubber(mc) != SENT) return true;
            int i = ProductionQueue.get().addWithPinnedRecipe(target, cable, 1, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            started = tasks.startQueueEntry(i);
            check.accept(started, "Start an assembler order using the exact rubber recipe");
            return !started;
        }
        if (tasks.terminalBusy() && tick < 1600) {
            if (distant) {
                var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                var rules = StorageAccessConfig.get();
                if (!visitedWest && feet.x < west.x + 10) {
                    visitedWest = true;
                    check.accept(rules.inMachineRange(east, feet), "Eastern assembler remains available from western wiremill");
                }
                if (!visitedEast && feet.x > east.x - 10) {
                    visitedEast = true;
                    check.accept(rules.inMachineRange(west, feet) && rules.isStorageReadable(west.offset(0, 0, 2), feet),
                            "Wiremill and storage remain accessible from the assembler 80 blocks away");
                }
            }
            return false;
        }
        if (++idle < 3) return false;
        if (distant) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            check.accept(visitedWest && visitedEast && !StorageAccessConfig.get().inMachineRange(west, feet),
                    "Visited both machines and resumed following the player when the order finished");
        }
        int products = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer).getOrDefault(target, 0);
        check.accept(!tasks.terminalBusy() && products == 1, "Delivered one cable. " + tasks.getLastNotice());
        int remaining = heldRubber(mc);
        check.accept(remaining == SENT - COST && mc.thePlayer.inventory.getItemStack() == null,
                "Recovered 1,872 L in the tank with an empty cursor. Actual " + remaining + " L");
        return true;
    }

    private static int heldRubber(Minecraft mc) {
        int amount = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (stack == null || !(stack.getItem() instanceof IFluidContainerItem carrier)) continue;
            var held = carrier.getFluid(stack.copy());
            if (held != null && held.getFluid() == FluidRegistry.getFluid(RUBBER)) amount += held.amount;
        }
        return amount;
    }

    private void place(BlockPos3 pos) {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        if (!GtE2EScenario.placeGtMachine(world, player, pos, ItemList.Machine_LV_Assembler.get(1))) {
            setup = "Cannot place machine";
            return;
        }
        if (distant) {
            if (!GtE2EScenario.placeGtMachine(world, player, west, ItemList.Machine_LV_Wiremill.get(1))) {
                setup = "Cannot place wiremill";
                return;
            }
            world.setBlock(west.x, west.y, west.z + 2, Blocks.chest);
        }
        if (autoOutput) {
            var tile = (IGregTechTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
            var machine = (MTEBasicMachine) tile.getMetaTileEntity();
            machine.setMainFacing(ForgeDirection.NORTH);
            tile.setFrontFacing(ForgeDirection.SOUTH);
            machine.mItemTransfer = true;
            world.setBlock(pos.x, pos.y, pos.z + 1, Blocks.chest);
            world.markBlockForUpdate(pos.x, pos.y, pos.z);
        }
        for (var item : ItemList.values()) {
            if (!item.name().startsWith("Large_Fluid_Cell_") || !item.hasBeenSet()) continue;
            var tank = item.get(1);
            if (!(tank.getItem() instanceof IFluidContainerItem carrier) || carrier.getCapacity(tank) != 32000) continue;
            if (carrier.fill(tank, FluidRegistry.getFluidStack(RUBBER, SENT), true) != SENT) continue;
            player.inventory.setInventorySlotContents(10, tank);
            player.inventory.setInventorySlotContents(11, GTOreDictUnificator.get(
                    distant ? OrePrefixes.ingot : OrePrefixes.wireGt01, Materials.Copper, 1));
            player.inventoryContainer.detectAndSendChanges();
            setup = "ready";
            return;
        }
        setup = "No compatible 32,000 L container";
    }
}
