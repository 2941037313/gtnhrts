package com.gtnhrts.production.execution;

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
