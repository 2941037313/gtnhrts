package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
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
        assertTrue(MachineProcessAction.roomForCasting(1, 64, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(1, 65, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(0, 1, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(1, 1, 64, false));
        assertTrue(MachineProcessAction.roomForCasting(2, 64, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(2, 80, 64, false));
        assertTrue(MachineProcessAction.roomForCasting(3, 80, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(3, 33, 16, false));
        assertFalse(MachineProcessAction.roomForCasting(36, Integer.MAX_VALUE, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(3, 1, 0, false));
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

    @Test void dangerousFilledCellStaysInTheMachineUnlessThereIsASafeAlternative() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var regular = new ItemStack(new Cell(), 4);
        var insulated = new ItemStack(new Cell());
        player.setInventorySlotContents(9, regular);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        java.util.function.Predicate<ItemStack> safe = filled -> {
            assertEquals(1000, ((Cell) filled.getItem()).getFluid(filled).amount);
            return filled.getItem() == insulated.getItem();
        };
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(1000), Map.of(), null, safe));
        player.setInventorySlotContents(10, insulated);
        var result = FluidGuiHelper.findCarryableContainer(slots, fluid(1000), Map.of(), null, safe);
        assertNotNull(result);
        assertSame(insulated, result.source().getStack());
        assertFalse(regular.hasTagCompound());
        assertEquals(4, regular.stackSize);
        assertFalse(insulated.hasTagCompound());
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
            assertFalse(first.canKeepInput("water"), "another stage still needs this water");
            assertTrue(MachineTransfer.hasFinishedRemainder(first, tile), "reclaim the verified remainder for that stage");
            assertSame(slot, MachineTransfer.finishedRemainder(first, tile, window));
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

    private static ActiveMachineRun diodeRunWithStandingPolymer() {
        var polymer = ItemKey.fluid("water");
        var wire = ItemKey.of("test:fine_wire");
        var diode = ItemKey.of("test:diode");
        var machine = WorldStation.gtMachine(new BlockPos3(3581, 100, 659), "gt.recipe.assembler", "HV Assembler", 3, 1, -1);
        var recipe = new RecipeStep("diode", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 200,
                List.of(IngredientSpec.consumed(polymer, 144), IngredientSpec.consumed(wire, 4)),
                List.of(), false, diode, 4, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, machine, 4, 16,
                Map.of(polymer, 576, wire, 16), List.of()), 0);
        run.recordInitialStandingInputFluid("water", 524);
        assertEquals(52, run.creditStandingInput(polymer, 524));
        return run;
    }

    @Test void workstationFixedCellsFinishTheLast52LitresWhileProtectingSiblingDemandAndSolidReservations() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        // 定量单元：只能装满 144 L，无法回收 92 L 尾数。
        var fixedCell = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 144; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 144 ? super.fill(s, f, commit) : 0;
            }
        };
        var full23 = new ItemStack(fixedCell, 23);
        fixedCell.fill(full23, fluid(144), true);
        var empty20 = new ItemStack(fixedCell, 20);
        player.setInventorySlotContents(9, full23);
        player.setInventorySlotContents(10, empty20);

        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var backing = new FluidTank(32000);
        backing.setFluid(fluid(524));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(524), false, false);

        var run = diodeRunWithStandingPolymer();
        run.sharedFluidDemand.add("water");
        run.sharedFluidDemandMb.put("water", 576);

        // #77 回归：背包有 23 只 144 L 定量单元和 20 只空定量单元，倒入 1 只后仍余 3168 L >= 576 L。
        var chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true);
        assertNotNull(chosen);
        assertSame(full23, chosen.slot.getStack());
        assertEquals(1, chosen.maxPourableCount);
        assertTrue(chosen.keepSharedRemainder);

        // 模拟真实倾倒 1 只单元，核对入账不欠借液且登记本机 92 L 余液。
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var receipt = new MachineTransfer.Fluid(mc, window, tank, full23, fluid(144), ItemKey.fluid("water"),
                    new ItemStack(fixedCell), 144, 1, false, false, true);
            receipt.keepSharedRemainder = chosen.keepSharedRemainder;
            full23.stackSize = 22;
            long liveRemaining = FluidGuiHelper.countUnreservedFluidMb(mc, "water", Map.of());
            assertEquals(22L * 144, liveRemaining);
            assertEquals(52, receipt.confirmInput(run, run.assignedStation.pos, tile, 144,
                    ItemKeyAdapter.fromStack(empty20), true, liveRemaining));
            assertEquals(0, run.borrowedMb);
            assertFalse(run.hasFluidReturns());
            tank.setValue(fluid(92), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, tank));
        }

        // 背包余量不足后续工序需求时必须拒绝，严禁挪用后续工序预留。
        var tightRun = diodeRunWithStandingPolymer();
        tightRun.sharedFluidDemand.add("water");
        tightRun.sharedFluidDemandMb.put("water", 576);
        full23.stackSize = 4; // 4 * 144 = 576，倒完 1 只后仅剩 432 < 576
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), tightRun, tank, true));
        var resupply = FluidGuiHelper.sharedSupplyForWholePour(
                slots, ItemKey.fluid("water"), 52, Map.of(), tightRun, tank);
        assertNotNull(resupply);
        assertEquals(144, resupply.missing(576));
        assertEquals(576, resupply.missing(144));
        assertEquals(0, resupply.missing(720));
        assertEquals(0, resupply.missing(2_147_483_648L));

        // 拆堆容器叠合实体预留时禁止重复记账：2 格各 3 只共 6 只，预留 2 只作物品后仅余 4 只（576 L），倒 1 只剩 432 < 576 必拒。
        var stackA = new ItemStack(fixedCell, 3);
        var stackB = new ItemStack(fixedCell, 3);
        fixedCell.fill(stackA, fluid(144), true);
        fixedCell.fill(stackB, fluid(144), true);
        player.setInventorySlotContents(9, stackA);
        player.setInventorySlotContents(10, stackB);
        var cellKey = ItemKeyAdapter.fromStack(stackA);
        assertEquals(4L * 144, FluidGuiHelper.countUnreservedFluidMb(mc, "water", Map.of(cellKey, 2)));
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 2), tightRun, tank, true));
        // 仅预留 1 只作物品时，未预留 5 只（720 L），倒 1 只剩 576 L == 576 L，允许且仅倒 1 只。
        var exactSpare = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 1), tightRun, tank, true);
        assertNotNull(exactSpare);
        assertEquals(1, exactSpare.maxPourableCount);
        assertTrue(exactSpare.keepSharedRemainder);

        // 若背包有可分装的通用空单元，仍优先走原回收路径（keepSharedRemainder == false），不把可回收余液留在机内。
        player.setInventorySlotContents(11, new ItemStack(new Cell()));
        var recoverable = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 1), tightRun, tank, true);
        assertNotNull(recoverable);
        assertFalse(recoverable.keepSharedRemainder);

        // 允许用完末只普通单元，但必须给其他工序留足同种液体。
        var solidifier = runWithEighteen();
        solidifier.sharedFluidDemand.add("water");
        solidifier.sharedFluidDemandMb.put("water", 18);
        var bigFixed = new Cell() {
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 1000 ? super.fill(s, f, commit) : 0;
            }
        };
        var bigCells = new ItemStack(bigFixed, 4);
        bigFixed.fill(bigCells, fluid(1000), true);
        player.setInventorySlotContents(9, bigCells);
        player.setInventorySlotContents(10, null);
        player.setInventorySlotContents(11, null);
        var last = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), solidifier, tank, true);
        assertNotNull(last);
        assertTrue(last.finishCell);
        assertEquals(1, last.maxPourableCount);
        bigCells.stackSize = 1;
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), solidifier, tank, true));
        assertNull(FluidGuiHelper.sharedSupplyForWholePour(
                slots, ItemKey.fluid("water"), 18, Map.of(), solidifier, tank));
    }

    @Test void assemblerUsesTheSamePartlyFilledTankTwiceToGetAllTheSiliconeBack() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var key = ItemKey.fluid("water");
        var station = WorldStation.gtMachine(new BlockPos3(20, 66, 82), "gt.recipe.assembler", "assembler", 1, 1, -1);
        var recipe = new RecipeStep("cable", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 144)), List.of(), false, ItemKey.of("test:cable"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, station, 64, 64, Map.of(key, 9_216), List.of()), 0);
        var backing = new FluidTank(64_000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        var bulk = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 128_000_000; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                int held = getFluid(s) == null ? 0 : getFluid(s).amount;
                int add = Math.min(f.amount, getCapacity(s) - held);
                if (commit) {
                    if (!s.hasTagCompound()) s.setTagCompound(new NBTTagCompound());
                    s.getTagCompound().setInteger("amount", held + add);
                }
                return add;
            }
            @Override public FluidStack drain(ItemStack s, int amount, boolean commit) {
                int held = getFluid(s).amount;
                if (commit) s.getTagCompound().setInteger("amount", Math.max(0, held - amount));
                return fluid(Math.min(amount, held));
            }
        };
        var carrier = new ItemStack(bulk);
        bulk.fill(carrier, fluid(108_432), true);
        player.setInventorySlotContents(9, carrier);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS);
             var adapter = org.mockito.Mockito.mockStatic(ItemKeyAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(org.mockito.ArgumentMatchers.any())).thenReturn(true);
            var pour = new MachineTransfer.Fluid(mc, window, tank, carrier, fluid(108_432), key,
                    new ItemStack(bulk), 108_432, 1, true, false, true);
            bulk.drain(carrier, 64_000, true);
            assertEquals(9_216, pour.confirmInput(run, station.pos, tile, 64_000, null, true));
            run.collectedOutput = 64;
            backing.setFluid(fluid(54_784));
            tank.setValue(fluid(54_784), false, false);
            assertSame(tank, MachineTransfer.finishedRemainder(run, tile, window));
            assertFalse(FluidGuiHelper.canDrainInto(tank, carrier));
            ItemStack second = new ItemStack(bulk);
            bulk.fill(second, fluid(5_000), true);
            player.setInventorySlotContents(1, second);
            var refill = MachineTransfer.returnTank(mc, tile, tank.getValue(), Map.of());
            assertNotNull(refill);
            assertEquals(9, refill.inventoryIndex(), "use the original tank, not the first one of the same model");
            assertEquals(9_216, refill.added());
            assertEquals(44_432, bulk.getFluid(carrier).amount, "simulation must leave the real tank alone");
            var first = refill.begin(mc, window, tank, carrier);
            assertNotNull(first);
            player.setInventorySlotContents(9, null);
            player.setItemStack(carrier);
            first.sent = 1;
            bulk.drain(carrier, 9_216, true);
            assertEquals(0, first.received(mc, tank, true), "wait for the matching tank update");
            backing.setFluid(fluid(64_000));
            tank.setValue(fluid(64_000), false, false);
            int added = first.received(mc, tank, true);
            assertEquals(9_216, added);
            var drain = first.collectAfterTopUp(mc, window, tank, tile, added);
            assertNotNull(drain);
            assertEquals("FLUID_IN", pour.transferKind());
            assertEquals("REMAINDER_TOP_UP", first.transferKind());
            assertEquals("REMAINDER_RETURN", drain.transferKind());
            assertTrue(MachineTransfer.leftByUs(tile, window, tank));
            assertTrue(FluidGuiHelper.canDrainInto(tank, carrier));
            assertEquals(35_216, bulk.getFluid(carrier).amount);
            drain.sent = 1;
            bulk.fill(carrier, fluid(64_000), true);
            backing.setFluid(null);
            tank.setValue(null, false, false);
            assertEquals(64_000, drain.received(mc, tank, true));
            player.setItemStack(null);
            player.setInventorySlotContents(9, carrier);
            drain.confirmDrain(tile, drain.received(mc, tank, false));
            assertEquals(99_216, bulk.getFluid(carrier).amount);
            assertEquals(5_000, bulk.getFluid(second).amount);
            assertEquals(64_000, run.getPouredInputFluidMb("water"), "the first return click is not another input");
            assertNull(MachineTransfer.retainedInput(run, tile));
        }
    }

    @Test void wholeBulkTankRequiresSpareSupplyAndVerifiedRemainderBeforeTheReturnTrip() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        // 只能整罐装卸，无法原样接回 31,948 L，必须等工序结束后另取容器。
        var bulk = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 32_000; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == getCapacity(s) ? super.fill(s, f, commit) : 0;
            }
        };
        var full = new ItemStack(bulk);
        assertEquals(32_000, bulk.fill(full, fluid(32_000), true));
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var backing = new FluidTank(64_000);
        backing.setFluid(fluid(524));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(524), false, false);
        var run = diodeRunWithStandingPolymer();
        run.sharedFluidDemand.add("water");
        run.sharedFluidDemandMb.put("water", 576);
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        try (var adapter = org.mockito.Mockito.mockStatic(ItemKeyAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS);
             var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(full)).thenReturn(true);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true));
            var supply = FluidGuiHelper.sharedSupplyForWholePour(
                    slots, ItemKey.fluid("water"), 52, Map.of(), run, tank);
            assertNotNull(supply);
            assertEquals(576, supply.missing(32_000));

            // 另一只不可拆分的同型罐覆盖后续工序，本台只投一只。
            var second = full.copy();
            player.setInventorySlotContents(10, second);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(second)).thenReturn(true);
            var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true);
            assertNotNull(selected);
            assertEquals(1, selected.maxPourableCount);
            assertTrue(selected.keepSharedRemainder);
            var move = new MachineTransfer.Fluid(mc, window, tank, full, fluid(32_000), ItemKey.fluid("water"),
                    new ItemStack(bulk), 32_000, 1, false, false, true);
            move.keepSharedRemainder = true;
            assertEquals(52, move.confirmInput(run, run.assignedStation.pos, tile, 32_000, null, true, 32_000L));
            run.remainingItemsToLoad.clear();
            run.collectedOutput = 16;
            tank.setValue(fluid(31_948), false, false);
            assertSame(tank, MachineTransfer.finishedRemainder(run, tile, window));
            assertNull(MachineTransfer.retainedInput(run, org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class)));
            // 同一台机器被别人补过液，也绝不按旧数回抽。
            tank.setValue(fluid(31_949), false, false);
            assertNull(MachineTransfer.finishedRemainder(run, tile, window));
            assertNull(MachineTransfer.retainedInput(run, tile));
        }
    }
}
