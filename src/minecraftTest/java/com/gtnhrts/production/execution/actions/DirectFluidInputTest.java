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
    @Test void meteredCellReservesRoomForTheWholeOrderAndTheMold() {
        assertFalse(MachineProcessAction.roomForCasting(1, 1, 64));
        assertTrue(MachineProcessAction.roomForCasting(2, 64, 64));
        assertFalse(MachineProcessAction.roomForCasting(2, 80, 64));
        assertTrue(MachineProcessAction.roomForCasting(3, 80, 64));
        assertFalse(MachineProcessAction.roomForCasting(3, 33, 16));
        assertFalse(MachineProcessAction.roomForCasting(36, Integer.MAX_VALUE, 64));
        assertFalse(MachineProcessAction.roomForCasting(3, 1, 0));
    }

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

    @Test void gtTankAcceptsRegisteredFullCellsOnlyWhenTheWholeAmountAndReturnAreKnown() {
        var water = fluid(1000);
        var fixed = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 0; }
            @Override public FluidStack getFluid(ItemStack s) { return water; }
        };
        var full = new ItemStack(fixed, 5, 30013);
        var empty = new ItemStack(new Cell());
        java.util.function.Function<ItemStack, ItemStack> drain = one -> {
            assertNotSame(full, one);
            assertEquals(1, one.stackSize);
            return empty;
        };
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 1000, one -> null));
        var accepted = FluidDisposeAction.TankFeed.select(full, true, 1000, drain);
        assertSame(water, accepted.fluid());
        assertSame(empty, accepted.fixedReturn());
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 999, drain));
        assertNull(FluidDisposeAction.TankFeed.select(full, false, 1000, drain));
        assertEquals(5, full.stackSize);
        empty.stackSize = 2;
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 1000, drain));
    }

    @Test void anExternalTankCannotPromiseToReturnAnOverfillLikeADirectMachine() {
        var cell = new Cell();
        var held = new ItemStack(cell);
        cell.fill(held, fluid(30), true);
        assertNull(FluidDisposeAction.TankFeed.select(held, true, 18));
        assertEquals(30, FluidDisposeAction.TankFeed.select(held, true, 30).fluid().amount);
        assertEquals(30, cell.getFluid(held).amount);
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

    @Test void onlySharedHatchesRequireTheWholeFillToFitTheQuota() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var full = new ItemStack(new Cell());
        var small = new ItemStack(new Cell() {
            @Override public int getCapacity(ItemStack s) { return 250; }
        });
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var ordinary = FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false);
        assertNotNull(ordinary);
        assertSame(full, ordinary.source().getStack());
        assertEquals(1000, ordinary.unitMb());
        assertNull(FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 250));
        player.setInventorySlotContents(10, small);
        var fit = FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 250);
        assertNotNull(fit);
        assertEquals(250, fit.unitMb());
        assertSame(small, fit.source().getStack());
        assertNull(FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 249));
        assertEquals(125, FluidGuiHelper.findDrainContainer(slots, fluid(125), Map.of(), null, false, 125).unitMb());
        assertFalse(full.hasTagCompound());
        assertFalse(small.hasTagCompound());
    }

    @Test void noSparePartialCellIsNeededWhenTheDedicatedTankCanKeepTheRemainder() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell() {
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 30 ? super.fill(s, f, commit) : 0;
            }
        };
        var full = new ItemStack(cell);
        cell.fill(full, fluid(30), true);
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, false));
        assertSame(full, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true)
                .slot.getStack());
        run.sharedFluidDemand.add("water");
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true));
        assertEquals(30, cell.getFluid(full).amount);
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

    @Test void preferACompleteSafePourToStrandingTheLastPartOfASolidifierBatch() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var cell = new Cell();
        var partial = new ItemStack(cell);
        var enough = new ItemStack(cell);
        var exact = new ItemStack(cell);
        cell.fill(partial, fluid(14), true);
        cell.fill(enough, fluid(30), true);
        cell.fill(exact, fluid(18), true);
        player.setInventorySlotContents(9, partial);
        player.setInventorySlotContents(10, enough);
        var tank = new FluidSlotSyncHandler(new FluidTank(8000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        var chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true);
        assertSame(enough, chosen.slot.getStack());
        player.setInventorySlotContents(11, exact);
        chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true);
        assertSame(exact, chosen.slot.getStack());
    }

    @Test void aRodMoldCanUseOneExactCellAndLeaveEightLitresInTheOriginalTank() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var cell = new Cell();
        var held = new ItemStack(cell);
        cell.fill(held, fluid(144), true);
        player.setInventorySlotContents(9, held);
        var input = new FluidTank(1000);
        input.setFluid(fluid(8));
        var tank = new FluidSlotSyncHandler(input).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(8), false, false);
        var key = ItemKey.fluid("water");
        var mold = ItemKey.of("test:rod_mold");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.fluidsolidifier", "HV", 3, 1, -1);
        var step = new RecipeStep("rod", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 72), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:rod"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, step, machine, 2, 2, Map.of(key, 144), List.of(mold)), 0);
        run.recordInitialStandingInputFluid("water", 8);
        assertEquals(136, run.creditStandingInput(key, 8));
        var topUp = new ItemStack(cell);
        cell.fill(topUp, fluid(136), true);
        player.setInventorySlotContents(10, topUp);
        var normal = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 136, Map.of(), run, tank, true);
        assertSame(topUp, normal.slot.getStack());
        player.setInventorySlotContents(10, null);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 136, Map.of(), run, tank, true));
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(ItemKeyAdapter.fromStack(held), 1), tank));
        tank.setValue(fluid(9), false, false);
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank));
        tank.setValue(fluid(8), false, false);
        held.getTagCompound().setInteger("amount", 152);
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank));
        assertEquals(136, run.remainingFluidsToLoad.get(key));
        held.getTagCompound().setInteger("amount", 144);
        var chosen = MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank);
        assertNotNull(chosen);
        assertSame(held, chosen.slot.getStack());
        assertEquals(1, chosen.maxPourableCount);
        assertEquals(144, run.remainingFluidsToLoad.get(key));
        assertEquals(144, cell.getFluid(held).amount);
        assertEquals(8, tank.getValue().amount);
        assertEquals(0, run.getPouredInputFluidMb("water"));
        assertEquals(144, run.confirmFluidInput(machine.pos, key, 144, null, true));
        assertFalse(run.hasFluidReturns());
        assertFalse(run.canKeepInput("water"));
    }

    @Test void onlyTheVerifiedRemainderOnTheSameLiveTankCanBeReusedOrMoved() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var other = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var cell = new Cell();
        var full = new ItemStack(cell);
        cell.fill(full, fluid(30), true);
        var slot = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var first = runWithEighteen();
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(slot));
            var receipt = new MachineTransfer.Fluid(mc, window, slot, full, fluid(30), ItemKey.fluid("water"),
                    new ItemStack(cell), 30, 1, false, false, true);
            assertEquals(18, receipt.confirmInput(first, first.assignedStation.pos, tile, 30, null, true));
            slot.setValue(fluid(12), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, slot));
            assertFalse(MachineTransfer.leftByUs(other, window, slot));
            assertFalse(MachineTransfer.hasFinishedRemainder(first, tile));
            assertNull(MachineTransfer.finishedRemainder(first, tile, window), "still producing");
            first.collectedOutput = 1;
            assertTrue(MachineTransfer.hasFinishedRemainder(first, tile), "return to the machine after collecting from a chest");
            assertFalse(MachineTransfer.hasFinishedRemainder(first, other));
            assertSame(slot, MachineTransfer.finishedRemainder(first, tile, window));
            assertNull(MachineTransfer.finishedRemainder(first, other, window));
            first.sharedFluidDemand.add("water");
            assertFalse(MachineTransfer.hasFinishedRemainder(first, tile), "do not reopen for reserved fluid");
            assertNull(MachineTransfer.finishedRemainder(first, tile, window), "reserved for another stage");
            first.sharedFluidDemand.clear();
            var next = runWithEighteen();
            next.recordInitialStandingInputFluid("water", 12);
            assertFalse(next.canKeepInput("water"));
            MachineTransfer.reuseInput(next, tile, window, slot, 12, 6);
            slot.setValue(fluid(6), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, slot));
            assertTrue(next.canKeepInput("water"));
            // A foreign top-up voids the attribution even if the level matches again later.
            slot.setValue(fluid(7), false, false);
            assertNull(MachineTransfer.finishedRemainder(first, tile, window));
            assertFalse(MachineTransfer.hasFinishedRemainder(first, tile), "a change in volume voids the return");
            assertFalse(MachineTransfer.leftByUs(tile, window, slot));
            slot.setValue(fluid(6), false, false);
            assertFalse(MachineTransfer.leftByUs(tile, window, slot));
        }
    }

    @Test void checksTheFilledCellAndActualSpaceBeforeDeclaringAFluidSafeToCollect() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var normal = new Cell();
        var safe = new Cell();
        player.setInventorySlotContents(9, new ItemStack(normal));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        java.util.function.Predicate<ItemStack> canCarry = stack ->
                stack.getItem() == safe && safe.getFluid(stack).amount == 144;
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
        var group = new ItemStack(safe, 4);
        player.setInventorySlotContents(10, group);
        var fit = FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry);
        assertNotNull(fit);
        assertSame(group, fit.source().getStack());
        assertFalse(group.hasTagCompound());
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(145), Map.of(), null, canCarry));
        for (int i = 0; i < 36; i++) if (player.getStackInSlot(i) == null)
            player.setInventorySlotContents(i, new ItemStack(normal, 64));
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
        group.stackSize = 1;
        assertNotNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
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
