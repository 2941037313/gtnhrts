package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FieldWorkTest {
    @Test void selectedFieldsShareWeedingAndBulkHarvestWithoutChangingThePlantingSite() {
        var mc = mock(Minecraft.class);
        var world = mc.theWorld = mock(WorldClient.class);
        var player = mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.playerController = mock(PlayerControllerMP.class);
        player.inventory = new InventoryPlayer(player);
        var spade = player.inventory.mainInventory[0] = new ItemStack(new Item());
        when(player.getCurrentEquippedItem()).thenReturn(spade);
        when(world.checkChunksExist(anyInt(),anyInt(),anyInt(),anyInt(),anyInt(),anyInt())).thenReturn(true);
        when(world.blockExists(anyInt(),anyInt(),anyInt())).thenReturn(true);
        var home = new CropsFarmZone("a","a",0,0,2,2,65,null);
        var neighbour = new CropsFarmZone("b","b",3,0,5,2,65,null);
        var first = new CropPlotState(new BlockPos3(1,65,1),"reed",1,1,1,false,false,false);
        var grass = new CropPlotState(new BlockPos3(2,65,1),"weed",1,1,1,false,false,true);
        var pending = new CropPlotState(new BlockPos3(1,65,2),"reed",1,1,1,true,false,false);
        var tile = mock(TileEntity.class);
        when(world.getTileEntity(1,65,2)).thenReturn(tile);
        var ready = new CropPlotState(new BlockPos3(3,65,1),"cropsnh:reed",1,1,1,true,false,false);
        var other = new CropPlotState(new BlockPos3(0,65,1),"oak",1,1,1,true,false,false);
        var field = new CropSchedule.Field(home,List.of(first,grass,other,pending),true);
        var site = new CropsFarmBuilderPlanner.FarmLayout(home,List.of(),List.of(first.pos.down()),
                List.of(first.pos),List.of(),0);
        var nav = mock(NavigationEngine.class);
        var input = mock(InputOverrideHandler.class);
        when(nav.input()).thenReturn(input);
        var weedHit = new InputOverrideHandler.AimHit(new Rotation(0,0),null);
        var pendingHit = new InputOverrideHandler.AimHit(new Rotation(10,0),null);
        var seedHit = new InputOverrideHandler.AimHit(new Rotation(45,0),null);
        when(input.rightClickBlockNow(eq(mc),any())).thenReturn(true);
        try (var crops = mockStatic(CropsNhRegistryBridge.class);
             var bank = mockStatic(CropSeedBank.class);
             var navigation = mockStatic(NavigationEngine.class);
             var aim = mockStatic(InputOverrideHandler.class)) {
            navigation.when(NavigationEngine::get).thenReturn(nav);
            aim.when(() -> InputOverrideHandler.getPlayerFeet(player)).thenReturn(first.pos);
            aim.when(() -> InputOverrideHandler.findReachableBlockHit(mc,grass.pos)).thenReturn(weedHit);
            aim.when(() -> InputOverrideHandler.findReachableBlockHit(mc,pending.pos)).thenReturn(pendingHit);
            aim.when(() -> InputOverrideHandler.findReachableBlockHit(mc,ready.pos)).thenReturn(seedHit);
            crops.when(CropsNhRegistryBridge::isAvailable).thenReturn(true);
            crops.when(() -> CropsNhRegistryBridge.isSpade(spade)).thenReturn(true);
            var lens = player.inventory.mainInventory[1] = new ItemStack(new Item());
            crops.when(() -> CropsNhRegistryBridge.isPlantLens(lens)).thenReturn(true);
            crops.when(() -> CropsNhRegistryBridge.readPlotState(pending.pos,tile)).thenReturn(pending);
            crops.when(() -> CropsNhRegistryBridge.needsLens(tile)).thenReturn(true);
            for (var p : List.of(first,grass,ready,other))
                crops.when(() -> CropsNhRegistryBridge.readPlotState(p.pos,null)).thenReturn(p);
            bank.when(() -> CropSeedBank.bestSlot(any(),eq("reed"),any())).thenReturn(-1);
            var inspections = mock(CropLens.class);
            var worker = new CropsNhAutoController(inspections);
            worker.beginStep(mc,new CropSchedule.Step(field,CropSchedule.Work.MULTIPLY,"reed",null,8),
                    site,Map.of(),new CropBreeding.StatGoal(1,1,1),false);
            var patrol = new CropCleanup();
            var zones = List.of(home,neighbour);
            assertEquals(CropCleanup.Result.CLEAR,patrol.tick(mc,zones,null));
            assertEquals(List.of(grass),patrol.fieldWork);
            for (int tick = 0; tick < 6; tick++) worker.tickSite(mc,patrol.fieldWork);
            verify(input).rightClickBlockNow(mc,weedHit);
            var bulk = new CropCleanup();
            bulk.tick(mc,zones,"reed");
            assertEquals(List.of(pending,grass,ready),bulk.fieldWork);
            for (int tick = 0; tick < 12; tick++) worker.tickSite(mc,bulk.fieldWork);
            verify(inspections).tryInspect(eq(pending.pos),anyLong());
            verify(input,never()).rightClickBlockNow(mc,pendingHit);
            for (int tick = 0; tick < 6; tick++) worker.tickSite(mc,bulk.fieldWork);
            verify(input).rightClickBlockNow(mc,seedHit);
            verify(mc.playerController,never()).clickBlock(anyInt(),anyInt(),anyInt(),anyInt());
        }
    }
}
