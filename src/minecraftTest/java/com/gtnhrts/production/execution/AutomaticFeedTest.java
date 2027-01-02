package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.*;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.common.covers.CoverArm;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityHopper;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticFeedTest {
    private final World world = mock(World.class);
    private final BlockPos3 machine = new BlockPos3(45, 66, 79);
    private final BlockPos3 box = machine.offset(0, 1, 0);
    private final TileEntity tile = mock(TileEntity.class, withSettings().extraInterfaces(IGregTechTileEntity.class));
    private final gregtech.api.interfaces.tileentity.ICoverable gt =
            gregtech.api.interfaces.tileentity.ICoverable.class.cast(tile);
    private final ItemKey powder = ItemKey.of("test:dolomite");

    AutomaticFeedTest() {
        when(world.blockExists(45, 66, 79)).thenReturn(true);
        when(world.blockExists(45, 67, 79)).thenReturn(true);
        when(world.getTileEntity(45, 66, 79)).thenReturn(tile);
        when(world.getTileEntity(45, 67, 79)).thenReturn(new TileEntityChest());
    }

    @Test void directionAndArmSlotMatter() {
        assertTrue(GtMachineInspector.autoInputs(world, machine, false).isEmpty());
        var arm = mock(CoverArm.class);
        when(gt.hasCoverAtSide(ForgeDirection.UP)).thenReturn(true);
        when(gt.getCoverAtSide(ForgeDirection.UP)).thenReturn(arm);
        when(arm.getExternalSlotId()).thenReturn(3);
        assertEquals(List.of(new GtMachineInspector.Feeder(box, 2)), GtMachineInspector.autoInputs(world, machine, false));
        when(arm.isExport()).thenReturn(true);
        assertTrue(GtMachineInspector.autoInputs(world, machine, false).isEmpty());
    }

    @Test void followOnlyAHopperPointingIntoTheMachine() {
        when(world.getTileEntity(45, 67, 79)).thenReturn(new TileEntityHopper());
        when(world.getBlockMetadata(45, 67, 79)).thenReturn(ForgeDirection.EAST.ordinal());
        assertTrue(GtMachineInspector.autoInputs(world, machine, false).isEmpty());
        when(world.getBlockMetadata(45, 67, 79)).thenReturn(ForgeDirection.DOWN.ordinal());
        assertEquals(box, GtMachineInspector.autoInputs(world, machine, false).get(0).pos());
        when(world.blockExists(45, 68, 79)).thenReturn(true);
        when(world.getTileEntity(45, 68, 79)).thenReturn(new TileEntityChest());
        assertEquals(box.offset(0,1,0), GtMachineInspector.autoInputs(world, machine, false).get(0).pos());
    }

    @Test void fullSingleSlotDoesNotTriggerAnImmediateVisit() {
        var feed = new AutomaticFeed(machine, new GtMachineInspector.Feeder(box, 0), powder, 10);
        feed.delivered(64, 1000);
        assertFalse(feed.refill(2000));
        feed.sample(64, 15000);
        assertEquals(0, feed.recover());
        feed.sample(16, 16000);
        assertTrue(feed.refill(16000));
    }

    @Test void feedOnceThenRefillAtLowStockAndReturnOnlyWhatWasTakenBack() {
        var arm = mock(CoverArm.class);
        when(gt.hasCoverAtSide(ForgeDirection.UP)).thenReturn(true);
        when(gt.getCoverAtSide(ForgeDirection.UP)).thenReturn(arm);
        var station = WorldStation.gtMachine(machine, "gt.recipe.electrolyzer", "Electrolyzer", 3, 0, -1);
        var recipe = new RecipeStep("dolomite", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(powder, 10)), List.of(), false, ItemKey.of("test:mg"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 320, 320,
                Map.of(powder, 3200), List.of()), station, 0L);
        try (var access = mockStatic(StorageAccessConfig.class)) {
            var rules = mock(StorageAccessConfig.class);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            when(rules.isLinePermitted(any())).thenReturn(true);
            assertFalse(AutomaticFeed.attach(world, run, Set.of(box)));
            assertTrue(AutomaticFeed.attach(world, run, Set.of()));
            assertTrue(run.usesExternalInput());
            assertFalse(AutomaticFeed.attach(world, run, Set.of()));
            var feed = run.autoFeed;
            var bag = new TripCapacity(key -> new com.gtnhrts.production.scheduling.SchedulingSnapshot.BagSpace(64, 0));
            int carry = bag.refill(run, Map.of(), Map.of(powder, 1728), 15).get(powder);
            assertTrue(carry > 128 && carry <= 15 * 64);
            assertEquals(0, carry % 10);
            var cells = ItemKey.of("test:cell");
            var mixed = bag.refill(run, Map.of(), Map.of(powder, 1728, cells, 128), 8);
            assertEquals(128, mixed.get(cells));
            assertTrue(mixed.get(powder) >= 10 && mixed.get(powder) <= 6 * 64);
            run.remainingItemsToLoad.put(powder, 2280);
            feed.delivered(920, 1000);
            feed.sample(800, 3000);
            assertFalse(feed.refill(5000));
            feed.sample(60, 17000);
            assertTrue(feed.refill(17001));
            assertEquals(0, feed.recover());
            feed.sample(60, 21000);
            feed.sample(60, 25000);
            feed.sample(60, 28000);
            assertEquals(60, feed.recover());
            feed.restore(run, 52);
            assertEquals(2332, run.remainingItemsToLoad.get(powder));
            assertEquals(8, feed.recover());
        }
    }
}
