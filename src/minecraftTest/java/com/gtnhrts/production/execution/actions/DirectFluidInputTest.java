package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKeyAdapter;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectFluidInputTest {
    private static final Fluid LIQUID = new Fluid("water");

    private static FluidStack fluid(int amount) {
        FluidStack stack = org.mockito.Mockito.mock(FluidStack.class);
        stack.amount = amount;
        org.mockito.Mockito.when(stack.getFluid()).thenReturn(LIQUID);
        org.mockito.Mockito.when(stack.copy()).thenAnswer(invocation -> fluid(stack.amount));
        org.mockito.Mockito.when(stack.isFluidEqual(org.mockito.ArgumentMatchers.any(FluidStack.class)))
                .thenAnswer(invocation -> ((FluidStack)invocation.getArgument(0)).getFluid() == LIQUID);
        return stack;
    }

    private static class Cell extends Item implements IFluidContainerItem {
        public FluidStack getFluid(ItemStack s) {
            int n = s.hasTagCompound() ? s.getTagCompound().getInteger("amount") : 0;
            return n == 0 ? null : fluid(n);
        }

        public int getCapacity(ItemStack s) { return 1000; }
        public int fill(ItemStack s, FluidStack f, boolean commit) {
            if (getFluid(s) != null || f.getFluid() != LIQUID) return 0;
            int n = Math.min(f.amount, getCapacity(s));
            if (commit) {
                s.setTagCompound(new NBTTagCompound());
                s.getTagCompound().setInteger("amount", n);
            }
            return n;
        }

        public FluidStack drain(ItemStack s, int amount, boolean commit) {
            var f = getFluid(s);
            if (f == null || amount < f.amount) return null;
            if (commit) s.setTagCompound(null);
            return f;
        }
    }

    private static ActiveMachineRun runWithEighteen() {
        var key = ItemKey.fluid("water");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.fluidsolidifier", "test", 1, 1, -1);
        var recipe = new RecipeStep("test", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 18)), List.of(), false, ItemKey.of("test:part"), 1, List.of());
        return new ActiveMachineRun(new PlannedStage(0, recipe, machine, 1, 1, Map.of(key, 18), List.of()), 0);
    }

    @Test void bothMachineAndExternalFeedPreserveSolidCellReservations() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var stack = new ItemStack(cell, 3);
        cell.fill(stack, fluid(30), true);
        player.setInventorySlotContents(9, stack);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        var reserved = ItemKeyAdapter.fromStack(stack);
        var water = ItemKey.fluid("water");
        var one = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(reserved, 2), run, tank);
        assertNotNull(one);
        assertEquals(1, one.maxPourableCount);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(reserved, 3), run, tank));
        assertNull(LinePortInventory.fluidFeed(slots.playerSlots, water, 18, Map.of()));
        var feed = LinePortInventory.fluidFeed(slots.playerSlots, water, 60, Map.of(reserved, 2));
        assertNotNull(feed);
        assertEquals(1, feed.count());
        assertEquals(30, feed.volume());
        assertNull(LinePortInventory.fluidFeed(slots.playerSlots, water, 90, Map.of(reserved, 3)));
        assertEquals(3, stack.stackSize);
        assertEquals(30, cell.getFluid(stack).amount);
    }

    @Test void exactCarrierWinsAndAnExistingInputBalancePreventsOverfill() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var larger = new ItemStack(cell);
        var exact = new ItemStack(cell);
        cell.fill(larger, fluid(30), true);
        cell.fill(exact, fluid(18), true);
        player.setInventorySlotContents(9, larger);
        player.setInventorySlotContents(10, exact);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        assertSame(exact, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank).slot.getStack());
        player.setInventorySlotContents(10, null);
        run.recordInitialStandingInputFluid("water", 2);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 16, Map.of(), run, tank));
        assertEquals(30, cell.getFluid(larger).amount);
    }

    @Test void selectsThirtyForEighteenWithoutModifyingTheActualCell() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest",false,27));
        var cell = new Cell();
        ItemStack held = new ItemStack(cell);
        cell.fill(held, fluid(30),true);
        player.setInventorySlotContents(9,held);
        var slots = ContainerSlotAdapter.inspect(window,null,null);
        var handler = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var fluid = ItemKey.fluid("water");
        var run = runWithEighteen();
        var machine = run.assignedStation;
        var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water",18,Map.of(),run,handler);
        assertNotNull(selected);
        assertSame(held,selected.slot.getStack());
        assertEquals(30,cell.getFluid(held).amount);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots,"water",18,Map.of(),run,handler.canDrainSlot(false)));
        // 真实空满容器在测试物品栏中完成一次投液、配方消耗与再装回。
        var original = held.copy();
        assertEquals(30,cell.drain(held,30,true).amount);
        var empty = ItemKey.of("test:cell");
        assertEquals(18,run.confirmFluidInput(machine.pos,fluid,30,empty));
        run.collectedOutput = 1;
        run.solidifierSettled = true;
        assertEquals(0,run.remainingFluidsToLoad.get(fluid));
        assertEquals(12,run.borrowedMb);
        assertFalse(run.canReleaseStation());
        var fit = FluidGuiHelper.findDrainContainer(slots,fluid(12),Map.of(),handler.canDrainSlot(true),true);
        assertNotNull(fit);
        assertEquals(12,fit.unitMb());
        assertEquals(12,cell.getFluid(fit.filled()).amount);
        run.confirmReturn(fit.unitMb());
        assertTrue(run.canReleaseStation());
        player.setInventorySlotContents(9,original);
        original.getTagCompound().setInteger("amount",36);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots,"water",18,Map.of(),run,handler.canDrainSlot(true)));
    }
}
