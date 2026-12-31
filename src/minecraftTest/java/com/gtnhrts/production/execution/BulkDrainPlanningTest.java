package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.FluidCarrierOrder;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BulkDrainPlanningTest {
    @Test void storagePicksOnePreferredFlaskThenOnlyEnabledAlternatives() {
        var previous = RtsConfig.fluidCarrierOrder;
        var oxygen = ItemKey.fluid("oxygen");
        var flask = ItemKey.of("gregtech:gt.Volumetric_Flask_Infinite", 0);
        var cell = ItemKey.of("IC2:itemFluidCell", 0);
        var bottle = new ItemStack(new Item());
        var small = new ItemStack(new Item());
        var recipe = new RecipeStep("split", RecipeStep.Kind.GT_MACHINE, "split", 1, -1, 10,
                List.of(), List.of(), false, oxygen, 64000, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 64000, Map.of(), List.of());
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var reservations = mock(JobReservations.class);
        var registry = mock(StationRegistry.class);
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(cell, 64);
        stock.put(flask, 1);
        when(registry.getStorageContentsSnapshot()).thenReturn(Map.of(new BlockPos3(1, 2, 3), stock));
        var fluid = mock(FluidStack.class);
        try (var world = mockStatic(StationRegistry.class); var adapter = mockStatic(ItemKeyAdapter.class);
             var fills = mockStatic(TankContainerFill.class); var gui = mockStatic(FluidGuiHelper.class)) {
            world.when(StationRegistry::get).thenReturn(registry);
            adapter.when(() -> ItemKeyAdapter.toStack(flask)).thenReturn(bottle);
            adapter.when(() -> ItemKeyAdapter.toStack(cell)).thenReturn(small);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(bottle.getItem())).thenReturn(flask.registryId);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(small.getItem())).thenReturn(cell.registryId);
            adapter.when(() -> ItemKeyAdapter.getContainerCapacity(bottle)).thenReturn(64000);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(any())).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(bottle)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.toFluidStack(any(), anyInt())).thenReturn(fluid);
            fills.when(() -> TankContainerFill.bulkFillAmount(bottle, fluid, 64000, false)).thenReturn(64000);
            gui.when(() -> FluidGuiHelper.simulatedFillMb(small, fluid)).thenReturn(1000);
            String id = flask.canonicalKey() + "~64000";
            var ordered = new FluidCarrierOrder(cell.canonicalKey(), id).move(id, cell.canonicalKey());
            var deficits = new LinkedHashMap<ItemKey, Integer>();
            RtsConfig.fluidCarrierOrder = ordered;
            assertTrue(FluidContainers.planLargeDrain(mc, stage, 0, deficits, reservations));
            assertEquals(Map.of(flask, 1), deficits);
            RtsConfig.fluidCarrierOrder = ordered.toggle(id);
            deficits.clear();
            assertTrue(FluidContainers.planLargeDrain(mc, stage, 0, deficits, reservations));
            assertEquals(Map.of(cell, 32), deficits, "only the first wave");
            RtsConfig.fluidCarrierOrder = ordered.toggle(id).toggle(cell.canonicalKey());
            deficits.clear();
            assertFalse(FluidContainers.planLargeDrain(mc, stage, 0, deficits, reservations));
            assertTrue(deficits.isEmpty());

            // A fixed cell cannot take the final half bucket. Re-evaluate the remaining volume.
            var tail = mock(FluidStack.class);
            adapter.when(() -> ItemKeyAdapter.toFluidStack(oxygen, 500)).thenReturn(tail);
            fills.when(() -> TankContainerFill.bulkFillAmount(bottle, fluid, 1500, false)).thenReturn(1500);
            fills.when(() -> TankContainerFill.bulkFillAmount(bottle, tail, 500, false)).thenReturn(500);
            var shortStage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1500, Map.of(), List.of());
            RtsConfig.fluidCarrierOrder = ordered.move(cell.canonicalKey(), id);
            assertTrue(FluidContainers.planLargeDrain(mc, shortStage, 0, deficits, reservations));
            assertEquals(Map.of(cell, 1, flask, 1), deficits);
        } finally {
            RtsConfig.fluidCarrierOrder = previous;
        }
    }

    @Test void keepOnlyTheSevenEmptyCellsStillNeededForSixteenDirectFills() {
        var empty = ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell");
        var full = ItemKey.of("gregtech:gt.metaitem.01#fluid=sulfurdioxide", 30651, "SO2");
        var recipe = new RecipeStep("gt_tank_fill:1:1:so2:1", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 1, 3, 60, List.of(IngredientSpec.consumed(empty, 1)),
                List.of(), false, full, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 16, 16, Map.of(empty, 16), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.clear();
        run.loadedOnce = true;
        run.collectedOutput = 9;
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var bag = mc.thePlayer.inventory.mainInventory;
        var item = new Item();
        bag[1] = new ItemStack(item, 7);
        bag[16] = new ItemStack(item, 12);
        var reservations = spy(new JobReservations(null, new boolean[1], Map.of(0, run)));
        doReturn(Map.of()).when(reservations).playerReservationsForStage(any());
        try (var adapter = mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.toStack(empty)).thenReturn(bag[1]);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(bag[1])).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.fromStack(bag[1])).thenReturn(empty);
            adapter.when(() -> ItemKeyAdapter.fromStack(bag[16])).thenReturn(empty);
            var supplies = new StageSupplies(reservations);
            assertEquals(1, ProductionJob.pickupSpace(run, 4, 0));
            assertEquals(2, ProductionJob.pickupSpace(run, 4, 2));
            assertEquals(7, ProductionJob.pickupSpace(run, 4, 7));
            assertEquals(Map.of(empty, 7), supplies.forCollection(mc, run, Map.of()));
            assertTrue(supplies.forCollection(mc, run, Map.of(empty, 7)).isEmpty());
            assertEquals(java.util.Set.of(1), reservations.drainSlots(mc, stage));
            bag[1].stackSize = 3;
            assertEquals(java.util.Set.of(1, 16), reservations.drainSlots(mc, null));
            run.collectedOutput = 16;
            assertTrue(reservations.drainSlots(mc, stage).isEmpty());
        }
    }

    private static final class AluminiumCell extends Item implements net.minecraftforge.fluids.IFluidContainerItem {
        private final FluidStack steel = mock(FluidStack.class);

        AluminiumCell() {
            steel.amount = 1296;
            when(steel.copy()).thenReturn(steel);
            when(steel.isFluidEqual(steel)).thenReturn(true);
        }

        public FluidStack getFluid(ItemStack stack) { return stack.hasTagCompound() ? steel : null; }
        public int getCapacity(ItemStack stack) { return 64000; }
        public int fill(ItemStack stack, FluidStack liquid, boolean commit) {
            if (liquid != steel || getFluid(stack) != null || liquid.amount > getCapacity(stack)) return 0;
            if (commit) stack.setTagCompound(new net.minecraft.nbt.NBTTagCompound());
            return liquid.amount;
        }
        public FluidStack drain(ItemStack stack, int amount, boolean commit) {
            if (getFluid(stack) == null || amount < steel.amount) return null;
            if (commit) stack.setTagCompound(null);
            return steel;
        }
    }

    @Test void releaseSteelWithThreeFreeSlotsKeepsTheFetchedAluminiumCell() throws Exception {
        var steel = ItemKey.fluid("molten.steel");
        var metal = ItemKey.of("gregtech:gt.metaitem.01", 32407, "大型铝流体单元");
        var item = new AluminiumCell();
        var cell = new ItemStack(item, 1, metal.meta);
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor", 2, -1, 10,
                List.of(), List.of(), false, steel, 1296, List.of());
        var stage = new ProductionPlan.PlannedStage(31, recipe, null, 1, 1296, Map.of(), List.of());
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var bag = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 32; i++) bag[i] = new ItemStack(new Item());
        bag[35] = cell;
        var run = new ActiveMachineRun(stage, 0);
        var reservations = spy(new JobReservations(null, new boolean[33], Map.of(31, run)));
        doReturn(Map.of()).when(reservations).playerReservationsForStage(any());
        var fluid = item.steel;
        try (var adapter = mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.canSupplyMachineFluid(cell)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(cell)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(cell)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.getContainerCapacity(cell)).thenReturn(64000);
            adapter.when(() -> ItemKeyAdapter.toFluidStack(steel, 1296)).thenReturn(fluid);
            assertEquals(3, ProductionInventory.freeSlots(mc));
            assertEquals(java.util.Set.of(35), reservations.drainSlots(mc, stage));
            int space = FluidContainers.collectSpace(mc, run, reservations);
            assertEquals(0, space);
            assertTrue(DrainCargo.canCollect(3, space));
            assertTrue(DrainCargo.canCollect(0, space));

            // Drive the real dispatch branch too, with this stage as the only remaining operation.
            var machine = com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(87, 66, -183),
                    recipe.machineId, "Fluid Extractor", 2, 1, -1);
            var last = new ProductionPlan.PlannedStage(0, recipe, machine, 1, 1296, Map.of(), List.of());
            var job = new ProductionJob(ProductionPlan.ok(steel, 1296, List.of(last), Map.of(), Map.of(), null));
            var pending = new ActiveMachineRun(last, 0);
            pending.loadedOnce = true;
            mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
            try (var client = mockStatic(Minecraft.class);
                 var world = mockStatic(StationRegistry.class);
                 var loader = mockStatic(cpw.mods.fml.common.Loader.class)) {
                client.when(Minecraft::getMinecraft).thenReturn(mc);
                world.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
                var dispatch = ProductionJob.class.getDeclaredMethod("executeReadyCollect", Minecraft.class, ActiveMachineRun.class);
                dispatch.setAccessible(true);
                dispatch.invoke(job, mc, pending);
                assertEquals(machine.pos, job.getHighlightedTarget());
                var active = ProductionJob.class.getDeclaredField("activeStep");
                active.setAccessible(true);
                var visit = assertInstanceOf(com.gtnhrts.production.execution.actions.MachineProcessAction.class, active.get(job));
                assertSame(pending, visit.getRun());
                assertSame(cell, bag[35]);
                assertNull(item.getFluid(cell));
                var result = com.gtnhrts.production.execution.gui.FluidGuiHelper.simulatedDrain(cell, fluid, false);
                assertNotNull(result);
                assertEquals(1296, result.unitMb());
                assertSame(fluid, item.getFluid(result.filled()));
                assertNull(item.getFluid(cell));
            }
        }
    }

    @Test void oversizedSameFluidRefillIsAvailableWithoutAnExtraInventorySlot() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var tank = new ItemStack(new Item());
        mc.thePlayer.inventory.setInventorySlotContents(3, tank);
        var water = mock(FluidStack.class);
        try (var adapter = mockStatic(ItemKeyAdapter.class);
             var fill = mockStatic(TankContainerFill.class)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(tank)).thenReturn(true);
            fill.when(() -> TankContainerFill.bulkFillAmount(tank, water, 144, TankContainerFill.Source.GUI))
                    .thenReturn(7856);
            var carried = FluidContainers.carried(mc, water, TankContainerFill.Source.GUI, 144, Map.of());
            assertTrue(carried.refill());
            assertEquals(7856, carried.volume());
            assertEquals(7856, carried.inPlace());
            tank.stackSize = 2;
            assertEquals(0, FluidContainers.carried(mc, water, TankContainerFill.Source.GUI, 144, Map.of()).inPlace());
        }
    }

    @Test void twoSmallProductsConsumeTwoDistinctTanksAndRespectAThirdReservation() {
        var water = ItemKey.fluid("water");
        var oxygen = ItemKey.fluid("oxygen");
        var metal = ItemKey.of("gregtech:gt.metaitem.01", 32405);
        var cell = new ItemStack(new Item(), 1, metal.meta);
        var recipe = new RecipeStep("split", RecipeStep.Kind.GT_MACHINE, "split", 1, -1, 10,
                List.of(), List.of(), false, water, 144, List.of(new RecipeStep.ItemAmount(oxygen, 250)));
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 144, Map.of(), List.of());
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var reservations = mock(JobReservations.class);
        when(reservations.reservedSolidItems()).thenReturn(Map.of(metal, 1));
        var registry = mock(StationRegistry.class);
        var pos = new BlockPos3(1, 2, 3);
        when(registry.getStorageContentsSnapshot()).thenReturn(Map.of(pos, Map.of(metal, 3)));
        var fluid = mock(FluidStack.class);
        try (var world = mockStatic(StationRegistry.class);
             var adapter = mockStatic(ItemKeyAdapter.class);
             var fills = mockStatic(TankContainerFill.class)) {
            world.when(StationRegistry::get).thenReturn(registry);
            adapter.when(() -> ItemKeyAdapter.toStack(metal)).thenReturn(cell);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(cell)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(cell)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.toFluidStack(any(), anyInt())).thenReturn(fluid);
            fills.when(() -> TankContainerFill.bulkFillAmount(eq(cell), eq(fluid), anyInt(), eq(false)))
                    .thenAnswer(call -> call.getArgument(2));
            var deficits = new LinkedHashMap<ItemKey, Integer>();
            assertTrue(FluidContainers.planLargeDrain(mc, stage, 0, deficits, reservations));
            assertEquals(Map.of(metal, 2), deficits);
            assertEquals(2, FluidContainers.usableDrainContainers(mc, water, Map.of(metal, 1)).large());
            when(registry.getStorageContentsSnapshot()).thenReturn(Map.of(pos, Map.of(metal, 2)));
            deficits.clear();
            assertFalse(FluidContainers.planLargeDrain(mc, stage, 0, deficits, reservations));
            assertEquals(Map.of(metal, 1), deficits);
            deficits.clear();
            FluidContainers.addEmptyFluidContainerDeficits(mc, deficits, 1, false, false, Map.of(metal, 1));
            assertEquals(Map.of(metal, 1), deficits);
        }
    }
}
