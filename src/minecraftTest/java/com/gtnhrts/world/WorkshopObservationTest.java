package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTankInfo;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkshopObservationTest {
    @Test void remoteCellsMustHaveTheRequestedFillAndUnknownIsNotEmpty() {
        var unit = new ItemStack(new net.minecraft.item.Item());
        unit.setTagCompound(new NBTTagCompound());
        unit.getTagCompound().setString("FluidName", "hydrogen");
        unit.getTagCompound().setInteger("Amount", 750);
        var large = unit.copy();
        large.getTagCompound().setInteger("Amount", 32000);
        var three = unit.copy();
        three.stackSize = 3;
        assertEquals(4, WorkshopObservations.countCells(unit, List.of(large, unit, three), true));
        assertEquals(0, WorkshopObservations.countCells(unit, List.of(large), true));
        assertEquals(-1, WorkshopObservations.countCells(unit, List.of(large), false));
    }

    public static final class Accessor {
        public Object world, player, tileEntity, mop;
        public NBTTagCompound remoteNbt;
        public long timeLastUpdate;
    }

    @Test void onlyNewRemotePayloadsForTheObservedBlockInThisWorldAreUsable() throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var accessor = new Accessor();
        accessor.world = mc.theWorld;
        accessor.player = mc.thePlayer;
        accessor.timeLastUpdate = 1000;
        accessor.mop = new MovingObjectPosition(-1, 55, 7, 2, Vec3.createVectorHelper(0, 0, 0));
        var tile = new TileEntity();
        tile.setWorldObj(mc.theWorld);
        tile.xCoord = -1;
        tile.yCoord = 55;
        tile.zCoord = 7;
        accessor.tileEntity = tile;
        when(mc.theWorld.blockExists(-1, 55, 7)).thenReturn(true);
        when(mc.theWorld.getTileEntity(-1, 55, 7)).thenReturn(tile);
        var tag = new NBTTagCompound();
        tag.setInteger("WailaX", -1);
        tag.setInteger("WailaY", 55);
        tag.setInteger("WailaZ", 7);
        accessor.remoteNbt = tag;
        var waila = new WailaObservation(accessor);
        assertNull(waila.poll(mc, 1000, false), "Old response predating the session");
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        assertSame(tile, waila.poll(mc, 1100, false).tile());
        assertNull(waila.poll(mc, 1200, false));
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        accessor.remoteNbt.setInteger("WailaY", 56);
        assertNull(waila.poll(mc, 1300, false));
        var second = new TileEntity();
        second.setWorldObj(mc.theWorld);
        second.yCoord = 55;
        second.zCoord = 7;
        accessor.tileEntity = second;
        accessor.mop = new MovingObjectPosition(0, 55, 7, 2, Vec3.createVectorHelper(0, 0, 0));
        accessor.timeLastUpdate = 1320;
        assertNull(waila.poll(mc, 1320, false));
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        assertSame(tile, waila.poll(mc, 1400, false).tile(), "Late reply belongs to the first controller");
        when(mc.theWorld.getTileEntity(-1, 55, 7)).thenReturn(new TileEntity());
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        assertNull(waila.poll(mc, 1450, false), "A replaced machine cannot inherit the reply");
        when(mc.theWorld.getTileEntity(-1, 55, 7)).thenReturn(tile);
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        assertNull(waila.poll(mc, 4000, false));
        accessor.world = mock(WorldClient.class);
        accessor.remoteNbt = (NBTTagCompound) tag.copy();
        assertNull(waila.poll(mc, 1300, false));
    }

    @Test void optionalSamePacketClockNeverChangesTheExecutionReading() {
        var tag = new NBTTagCompound();
        tag.setBoolean("isActive", true);
        tag.setInteger("progress", 0);
        tag.setInteger("maxProgress", 0);
        tag.setInteger("mProgresstime", 12);
        tag.setInteger("mMaxProgresstime", 24);
        var regular = GtObservation.read(tag, true, MachineReading.Source.WAILA, 1000);
        var hud = GtObservation.hudClock(tag, true, regular, 1000);
        assertEquals(12, hud.work().progress());
        assertEquals(24, hud.work().total());
        assertEquals(0, regular.work().total());
        assertEquals(0, regular.work().progress());
        tag.setInteger("maxProgress", 60);
        assertNull(GtObservation.hudClock(tag, true,
                GtObservation.read(tag, true, MachineReading.Source.WAILA, 1000), 1000));
        tag.setInteger("mProgresstime", 24);
        assertNull(GtObservation.hudClock(tag, true, regular, 1000));

        var single = new NBTTagCompound();
        single.setBoolean("isActiveSingleBlock", true);
        single.setInteger("progressSingleBlock", 22);
        single.setInteger("maxProgressSingleBlock", 24);
        single.setInteger("mProgresstime", 3);
        single.setInteger("mMaxProgresstime", 24);
        var before = GtObservation.read(single, false, MachineReading.Source.WAILA, 1000);
        assertEquals(22, before.work().progress());
        assertNull(GtObservation.hudClock(single, false, before, 1000));
        single.setInteger("progressSingleBlock", 0);
        single.setInteger("maxProgressSingleBlock", 0);
        var zero = GtObservation.read(single, false, MachineReading.Source.WAILA, 1250);
        var next = GtObservation.hudClock(single, false, zero, 1250);
        assertEquals(3, next.work().progress());
        assertEquals(24, next.work().total());
        assertEquals(0, zero.work().total());
    }

    @Test void expectedOutputsAndObservedSlotsAreSeparateEvenForLargeCountsAndMissingSlots() {
        var item = new ItemStack(new ItemFluidContainer(0, 1000), 1, 0);
        var tag = new NBTTagCompound();
        tag.setInteger("progressSingleBlock", 42);
        var data = new NBTTagCompound();
        data.setShort("id", (short) 121);
        data.setInteger("Count", 192);
        tag.setTag("inputItems1", data);
        tag.setTag("outputRecipeItems0", data);
        try (var stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.loadItemStackFromNBT(any())).thenAnswer(call -> item.copy());
            var single = GtObservation.read(tag, false, MachineReading.Source.WAILA, 1000);
            assertNull(single.work().allowed());
            assertEquals(192, single.inputs().get(0).amount());
            assertTrue(single.outputs().isEmpty());
            assertEquals(192, single.expected().get(0).amount());
            tag.setInteger("progress", 61);
            tag.setBoolean("hasProblems", true);
            tag.setInteger("maxParallelRecipes", 8);
            tag.setInteger("outputItemLength", 1);
            tag.setTag("outputItemStack0", data);
            tag.setInteger("outputItemCount0", 640);
            var multi = GtObservation.read(tag, true, MachineReading.Source.WAILA, 1000);
            assertTrue(multi.structure().maintenance());
            assertEquals(8, multi.structure().maxParallel());
            assertEquals(640, multi.expected().get(0).amount());
            assertTrue(multi.outputs().isEmpty());
            assertTrue(multi.inputs().isEmpty());
            assertEquals(1, item.stackSize);
        }
    }

    @Test void digitalChestUsesTheServerTotalOnceEvenWithAnOutputStackAndNeverGuessesTheType() {
        var tag = new NBTTagCompound();
        assertNull(GtObservation.digitalChest(tag));
        tag.setLong("itemCount", 4096);
        assertNull(GtObservation.digitalChest(tag));
        var item = new ItemStack(new ItemFluidContainer(0, 1000), 1, 0);
        var data = new NBTTagCompound();
        data.setShort("id", (short) 121);
        data.setInteger("Count", 64);
        tag.setTag("itemType", data);
        tag.setTag("outputItems1", data);
        try (var stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.loadItemStackFromNBT(any())).thenAnswer(call -> item.copy());
            assertEquals(4096, GtObservation.digitalChest(tag).get(0).stackSize);
            tag.setLong("itemCount", 2147483700L);
            assertEquals(com.gtnhrts.compat.UnifiedStorageBridge.MAX_SAFE_READ_COUNT,
                    GtObservation.digitalChest(tag).get(0).stackSize);
            tag.setLong("itemCount", 0);
            assertTrue(GtObservation.digitalChest(tag).isEmpty());
        }
        assertNull(GtObservation.digitalChest(null, 128L));
        assertTrue(GtObservation.digitalChest(null, 0L).isEmpty());
    }

    @Test void missingOrMalformedItemListsCannotDeclareTheChestEmpty() {
        var payload = new NBTTagCompound();
        assertFalse(GtObservation.completeInventory(payload, 0, 27));
        var values = new net.minecraft.nbt.NBTTagList();
        payload.setTag("Items", values);
        assertTrue(GtObservation.completeInventory(payload, 0, 27));
        var item = new NBTTagCompound();
        item.setByte("Slot", (byte) 4);
        values.appendTag(item);
        assertFalse(GtObservation.completeInventory(payload, 0, 27));
        assertTrue(GtObservation.completeInventory(payload, 1, 27));
        values.appendTag(item);
        assertFalse(GtObservation.completeInventory(payload, 2, 27));
    }

    @Test void wailaPluginsFluidInfoIncludesCapacityAndDistinguishesEmptyFromMissing() {
        var payload = new NBTTagCompound();
        assertFalse(GtObservation.emptyBus(payload));
        assertEquals(0, GtObservation.emptyTankCapacity(payload));
        payload.setTag("Inventory", new net.minecraft.nbt.NBTTagList());
        assertTrue(GtObservation.emptyBus(payload));
        var tanks = new net.minecraft.nbt.NBTTagList();
        var tank = new NBTTagCompound();
        tank.setInteger("capacity", 64000);
        tanks.appendTag(tank);
        payload.setTag("fluidInfo", tanks);
        assertEquals(64000, GtObservation.emptyTankCapacity(payload));
        var fluid = new NBTTagCompound();
        fluid.setString("FluidName", "oxygen");
        fluid.setInteger("Amount", 11716);
        tank.setTag("fluid", fluid);
        payload.setTag("Tanks", tanks);
        assertEquals(0, GtObservation.emptyTankCapacity(payload));
        var oxygen = mock(FluidStack.class);
        when(oxygen.getFluid()).thenReturn(new Fluid("oxygen"));
        oxygen.amount = 11716;
        try (var fluids = mockStatic(FluidStack.class)) {
            fluids.when(() -> FluidStack.loadFluidStackFromNBT(fluid)).thenReturn(oxygen);
            var read = GtObservation.storedFluids(payload);
            assertEquals(1, read.size());
            assertEquals(11716, read.get(0).amount());
            assertEquals(64000, read.get(0).capacity());
        }
    }

    @Test void holoTanksKeepIndependentCapacitiesAndIgnoreMissingLiquidsAndOtherDimensions() throws Exception {
        var fluid = mock(FluidStack.class);
        when(fluid.getFluid()).thenReturn(new Fluid("oxygen"));
        fluid.amount = 716;
        var tanks = List.of(new FluidTankInfo(null, 32000), new FluidTankInfo(fluid, 16000),
                new FluidTankInfo(fluid, 32000));
        var entries = Map.of(new HoloInventoryCacheTest.Coord(0, -10, 65, 21), tanks,
                new HoloInventoryCacheTest.Coord(1, -10, 65, 21), tanks);
        var cache = new HoloInventoryCache(Map.of(), entries, HoloInventoryCacheTest.Coord.class,
                HoloInventoryCacheTest.NamedData.class);
        var seen = new java.util.ArrayList<MachineReading.Content>();
        cache.readFluids(0, (pos, packet) -> seen.addAll(GtObservation.tanks(packet)));
        assertEquals(2, seen.size());
        assertEquals(ItemKeyAdapter.fromFluid(fluid), seen.get(0).key());
        assertEquals(716, seen.get(0).amount());
        assertEquals(16000, seen.get(0).capacity());
        assertEquals(32000, seen.get(1).capacity());
    }
}
