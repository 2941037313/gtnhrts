package com.gtnhrts.compat;

import com.gtnhrts.compat.FunctionalDrawer.Slot;
import com.gtnhrts.compat.FunctionalDrawer.View;
import com.gtnhrts.compat.StorageDrawerBridge.TakeResult;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.entity.player.PlayerCapabilities;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.gtnhrts.production.recipe.FluidCarrierChoice.score;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.FluidCarrierOrder;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FunctionalDrawerTest {
    private static final String TILE = "com.hfstudio.functionalstorage.common.tile.";
    private final Item item = new Item();
    private static final Fluid WATER = new Fluid("water");

    @Test void fullModdedHotbarUsesAnOrdinaryItemAndRestoresTheOriginalHand() {
        var mc = mock(Minecraft.class);
        var player = mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = player.inventory = new InventoryPlayer(player);
        player.capabilities = new PlayerCapabilities();
        player.capabilities.isFlying = true;
        mc.theWorld = mock(WorldClient.class);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
        var pos = new BlockPos3(40, 65, 25);
        var tile = mock(TileEntity.class);
        var block = mock(Block.class);
        when(tile.getBlockType()).thenReturn(block);
        var tool = new Item() {
            @Override public boolean onBlockStartBreak(ItemStack stack, int x, int y, int z, EntityPlayer player) {
                throw new AssertionError("Never invoke the tool hook");
            }
        };
        for (int i = 0; i < 9; i++) bag.mainInventory[i] = new ItemStack(tool);
        var hit = new MovingObjectPosition(40, 65, 25, 4, Vec3.createVectorHelper(40, 65.5, 25.5));
        try (var drawers = mockStatic(FunctionalDrawer.class, CALLS_REAL_METHODS);
             var nav = mockStatic(NavigationEngine.class)) {
            nav.when(NavigationEngine::get).thenReturn(mock(NavigationEngine.class, RETURNS_DEEP_STUBS));
            drawers.when(() -> FunctionalDrawer.aim(mc, pos, tile, 0))
                    .thenReturn(new InputOverrideHandler.AimHit(new Rotation(0, 0), hit));
            assertEquals(TakeResult.NO_HAND, FunctionalDrawer.take(mc, pos, tile, 0, false));
            bag.mainInventory[4] = new ItemStack(new Cell());
            bag.mainInventory[7] = new ItemStack(new Item() {});
            when(block.getPlayerRelativeBlockHardness(player, mc.theWorld, 40, 65, 25)).thenReturn(1.0f);
            assertEquals(TakeResult.INSTANT_BREAK, FunctionalDrawer.take(mc, pos, tile, 0, false));
            assertEquals(0, bag.currentItem);
            player.openContainer = new ContainerChest(bag, new InventoryBasic("other", false, 9));
            player.openContainer.windowId = 1;
            assertEquals(TakeResult.WINDOW, FunctionalDrawer.take(mc, pos, tile, 0, false));
            player.openContainer = null;
            bag.setItemStack(new ItemStack(item));
            assertEquals(TakeResult.CURSOR, FunctionalDrawer.take(mc, pos, tile, 0, false));
            bag.setItemStack(null);
            player.capabilities.isCreativeMode = true;
            assertEquals(TakeResult.CREATIVE, FunctionalDrawer.take(mc, pos, tile, 0, false));
            player.capabilities.isCreativeMode = false;
            verifyNoInteractions(mc.playerController);
            var hands = new java.util.ArrayList<Integer>();
            doAnswer(call -> hands.add(bag.currentItem)).when(mc.playerController).clickBlock(40, 65, 25, 4);
            when(block.getPlayerRelativeBlockHardness(player, mc.theWorld, 40, 65, 25)).thenReturn(0f);
            assertEquals(TakeResult.SENT, FunctionalDrawer.take(mc, pos, tile, 0, false));
            when(block.getPlayerRelativeBlockHardness(player, mc.theWorld, 40, 65, 25))
                    .thenAnswer(call -> bag.currentItem == 4 ? 1.1f : -1f);
            assertEquals(TakeResult.SENT, FunctionalDrawer.take(mc, pos, tile, 0, false));
            bag.mainInventory[8] = null;
            assertEquals(TakeResult.SENT, FunctionalDrawer.take(mc, pos, tile, 0, false));
            assertEquals(List.of(4, 7, 8), hands);
            assertEquals(0, bag.currentItem);
            verify(mc.playerController, times(3)).resetBlockRemoving();
        }
    }

    @Test void flyingVantageCannotUseTheWandsTemporaryReachAfterSwitchingHands() {
        assertEquals(4.5D, FunctionalDrawer.takeReach(12.5));
        assertEquals(4D, FunctionalDrawer.takeReach(4));
    }

    private static FluidStack water(int amount) {
        var sample = mock(FluidStack.class);
        sample.amount = amount;
        when(sample.getFluid()).thenReturn(WATER);
        when(sample.copy()).thenAnswer(call -> water(sample.amount));
        when(sample.isFluidEqual(org.mockito.ArgumentMatchers.any(FluidStack.class)))
                .thenAnswer(call -> ((FluidStack) call.getArgument(0)).getFluid() == WATER);
        return sample;
    }

    private static class Cell extends Item implements IFluidContainerItem {
        @Override public int getCapacity(ItemStack stack) { return 1000; }
        @Override public FluidStack getFluid(ItemStack stack) {
            return stack.hasTagCompound() ? water(stack.getTagCompound().getInteger("amount")) : null;
        }
        @Override public int fill(ItemStack stack, FluidStack resource, boolean commit) {
            int amount = Math.min(getCapacity(stack), resource.amount);
            if (commit) {
                stack.setTagCompound(new NBTTagCompound());
                stack.getTagCompound().setInteger("amount", amount);
            }
            return amount;
        }
        @Override public FluidStack drain(ItemStack stack, int amount, boolean commit) {
            var fluid = getFluid(stack);
            if (fluid == null || amount <= 0) return null;
            int drained = Math.min(fluid.amount, amount);
            if (commit) {
                if (drained == fluid.amount) stack.setTagCompound(null);
                else stack.getTagCompound().setInteger("amount", fluid.amount - drained);
            }
            return water(drained);
        }
    }

    @Test void configuredFlaskBeatsAStackOfUniversalCellsAndDisabledModelsNeverWin() {
        var original = RtsConfig.fluidCarrierOrder;
        var flask = new Cell() {
            @Override public int getCapacity(ItemStack stack) { return 64_000; }
        };
        var empty = new ItemStack(flask);
        var small = new ItemStack(new Cell(), 64, 0);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(flask)).thenReturn("gregtech:gt.Volumetric_Flask_Infinite");
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(small.getItem())).thenReturn("IC2:itemFluidCell");
            var cellId = FluidCarrierChoice.model(small);
            var flaskId = FluidCarrierChoice.model(empty);
            assertTrue(flaskId.endsWith("~64000"));
            assertTrue(score(small, 1000, 64000) > score(empty, 64000, 64000));
            var ordered = new FluidCarrierOrder(cellId, flaskId).move(flaskId, cellId);
            RtsConfig.fluidCarrierOrder = ordered;
            assertTrue(score(empty, 64000, 64000) > score(small, 1000, 64000));
            var filled = empty.copy();
            flask.fill(filled, water(64000), true);
            assertEquals(flaskId, FluidCarrierChoice.model(filled));
            assertTrue(ItemKeyAdapter.isBulkFluidCarrier(filled));
            assertTrue(ItemKeyAdapter.canSupplyMachineFluid(filled));
            RtsConfig.fluidCarrierOrder = ordered.toggle(flaskId).toggle(cellId);
            assertFalse(ItemKeyAdapter.canSupplyMachineFluid(filled));
            assertEquals(-1, ItemKeyAdapter.fluidSupplyScore(filled, 64000));
            assertEquals(-1, FluidCarrierChoice.tankScore(empty, 64000, 1000, true));
            assertEquals(-1, score(small, 1000, 64000));
            assertFalse(empty.hasTagCompound());
            assertEquals(64000, flask.getFluid(filled).amount);
        } finally {
            RtsConfig.fluidCarrierOrder = original;
        }
    }

    @Test void portableTankUsesOnlyTheAddedVolumeAndNeverMutatesTheOriginal() {
        var tank = new Cell() {
            @Override public int getCapacity(ItemStack stack) { return 4_000_000; }
            @Override public int fill(ItemStack stack, FluidStack resource, boolean commit) {
                int before = stack.hasTagCompound() ? getFluid(stack).amount : 0;
                int added = Math.min(resource.amount, getCapacity(stack) - before);
                if (commit) super.fill(stack, water(before + added), true);
                return added;
            }
        };
        var empty = new ItemStack(tank, 1, 120);
        var partial = empty.copy();
        tank.fill(partial, water(2_109_000), true);
        var small = new ItemStack(new Cell());
        var original = com.gtnhrts.RtsConfig.preferredFluidContainer;
        try (var adapter = org.mockito.Mockito.mockStatic(com.gtnhrts.production.recipe.ItemKeyAdapter.class,
                org.mockito.Mockito.CALLS_REAL_METHODS)) {
            adapter.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.getCachedRegistryId(tank))
                    .thenReturn("gregtech:gt.blockmachines");
            adapter.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.getCachedRegistryId(small.getItem()))
                    .thenReturn("IC2:itemFluidCell");
            adapter.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.isBulkFluidCarrier(
                    org.mockito.ArgumentMatchers.any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == tank);
            assertEquals(35_216, com.gtnhrts.production.execution.TankContainerFill.bulkFillAmount(
                    empty, water(35_216), 4_608, false));
            assertEquals(1_152_000, com.gtnhrts.production.execution.TankContainerFill.bulkFillAmount(
                    partial, water(1_152_000), 1_152_000, false));
            var result = partial.copy();
            tank.fill(result, water(1_152_000), true);
            var exchange = UnifiedStorageBridge.FluidExchange.verified(partial, result, water(1_152_000), 1_152_000, false);
            assertEquals(1_152_000, exchange.amount());
            var full = new FunctionalDrawer.Tank(0, water(1), 1_152_000, 1_152_000, false);
            var drawers = new FunctionalDrawer.Tanks(List.of(full), false, false);
            assertEquals(1_152_000, drawers.withdrawal(full, partial, 1_152_000).amount());
            assertNull(drawers.withdrawal(full, partial, 4_608));
            assertNull(new FunctionalDrawer.Tanks(List.of(full), false, true).withdrawal(full, partial, 1_152_000));
            var unfilled = new FunctionalDrawer.Tank(0, water(1), 500_000, 4_000_000, false);
            var storage = new FunctionalDrawer.Tanks(List.of(unfilled), false, false);
            var plan = storage.planWithdrawal(unfilled, partial, 500_000);
            assertNotNull(plan);
            assertEquals(2_109_000, plan.refill().poured());
            assertNull(tank.getFluid(plan.refill().intermediate()));
            assertEquals(2_609_000, plan.refill().drained());
            assertEquals(500_000, plan.net().amount());
            assertEquals(2_609_000, tank.getFluid(plan.net().output()).amount);
            assertNull(storage.withdrawal(unfilled, partial, 499_999));
            assertNull(new FunctionalDrawer.Tanks(List.of(unfilled), false, true).withdrawal(unfilled, partial, 500_000));
            assertNull(new FunctionalDrawer.Tanks(List.of(unfilled), true, false).withdrawal(unfilled, partial, 500_000));
            var nearlyFull = new FunctionalDrawer.Tank(0, water(1), 3_000_000, 4_000_000, false);
            var direct = new FunctionalDrawer.Tanks(List.of(nearlyFull), false, false)
                    .planWithdrawal(nearlyFull, partial, 1_891_000);
            assertNull(direct.refill(), "native insertion requires the whole 2,109,000 L");
            assertEquals(1_891_000, direct.net().amount());
            var shortFill = partial.copy();
            tank.fill(shortFill, water(100_000), true);
            assertEquals(100_000, exchange.partialResult(shortFill).amount());
            assertEquals(2_109_000, tank.getFluid(partial).amount);
            assertFalse(empty.hasTagCompound());
            for (String setting : List.of("AUTO", "missing:tank@5", "gregtech:gt.blockmachines@120")) {
                com.gtnhrts.RtsConfig.preferredFluidContainer = setting;
                assertTrue(score(partial, 1_152_000, 1_152_000) > score(empty, 1_152_000, 1_152_000));
                // A saved tank wins. Fresh settings and a missing legacy model use the early-game order.
                assertEquals(setting.equals("gregtech:gt.blockmachines@120"),
                        score(empty, 35_216, 4_608) > score(small, 1000, 4_608), setting);
            }
            com.gtnhrts.RtsConfig.preferredFluidContainer = "AUTO";
            assertTrue(com.gtnhrts.production.recipe.FluidCarrierChoice.tankScore(empty, 8000, 2000, true)
                    < score(small, 1000, 2000));
            com.gtnhrts.RtsConfig.preferredFluidContainer = "TANK";
            assertTrue(com.gtnhrts.production.recipe.FluidCarrierChoice.tankScore(empty, 8000, 1000, true)
                    > score(small, 1000, 1000));
            com.gtnhrts.RtsConfig.preferredFluidContainer = "UFC";
            assertTrue(score(small, 1000, 4_608) > score(empty, 35_216, 4_608));
        } finally {
            com.gtnhrts.RtsConfig.preferredFluidContainer = original;
        }
    }

    @Test void partialReturnMustReproduceTheExactCellIncludingAllNonFluidData() {
        var original = new ItemStack(new Cell());
        var fill = FunctionalDrawer.exchange(original, water(144));
        var returned = FunctionalDrawer.exchange(original, water(44)).output();
        var drain = FunctionalDrawer.exchange(fill.output(), null);
        assertEquals(44, fill.partialResult(returned).amount());
        assertEquals(100, drain.partialResult(returned).amount());
        assertEquals(144, drain.input().getTagCompound().getInteger("amount"));
        assertNull(drain.partialResult(fill.output()));
        assertNull(drain.partialResult(original));
        assertNull(drain.partialResult(FunctionalDrawer.exchange(original, water(145)).output()));
        returned.stackSize = 2;
        assertNull(drain.partialResult(returned));
        returned.stackSize = 1;
        returned.getTagCompound().setInteger("charge", 10);
        assertNull(drain.partialResult(returned));
        assertNull(fill.partialResult(returned));
    }

    @Test void drawerOffersItsRealBalanceAndOnlyAnEmptyCellMayWithdraw() {
        var original = new ItemStack(new Cell(), 4);
        var fill = FunctionalDrawer.exchange(original, water(144));
        assertNotNull(fill);
        assertEquals(144, fill.amount());
        assertEquals(1, fill.output().stackSize);
        assertEquals(4, original.stackSize);
        assertFalse(original.hasTagCompound());
        assertEquals(1000, FunctionalDrawer.exchange(original, water(1744)).amount());
        assertNull(FunctionalDrawer.exchange(fill.output(), water(1000)));
        var drain = FunctionalDrawer.exchange(fill.output(), null);
        assertNotNull(drain);
        assertEquals(144, drain.amount());
        assertTrue(drain.deposit());
        assertFalse(drain.output().hasTagCompound());
        assertEquals(144, fill.output().getTagCompound().getInteger("amount"));
        var lyingCell = new Cell() {
            @Override public int fill(ItemStack stack, FluidStack resource, boolean commit) { return 144; }
        };
        assertNull(FunctionalDrawer.exchange(new ItemStack(lyingCell), water(144)));
    }

    @Test void aLockedEmptyFluidFilterDoesNotAddStockButCanReceiveItsResource() {
        var filter = new FunctionalDrawer.Tank(0, water(1), 0, 5000, true);
        var closed = new FunctionalDrawer.Tank(1, null, 0, 5000, true);
        var full = new FunctionalDrawer.Tank(2, water(1), 3000, 3000, false);
        var level = new FunctionalDrawer.Tank(3, water(1), 144, 1000, true);
        var view = new FunctionalDrawer.Tanks(List.of(filter, closed, full, level), false, false);
        var stock = new java.util.LinkedHashMap<com.gtnhrts.production.recipe.ItemKey, Integer>();
        view.addStock(stock);
        assertEquals(java.util.Map.of(filter.key(), 3144), stock);
        assertSame(filter, view.destination(filter.key(), 1000));
        assertNull(view.destination(com.gtnhrts.production.recipe.ItemKey.fluid("lava"), 1000));
        assertNull(view.destination(filter.key(), 5001));
        assertEquals(144, level.offered().amount);
        assertEquals(1, level.template().amount);
    }

    @Test void firstReturnNeedsNoDelayAndASecondActivationWaitsOnlyAtTheSameDrawer() {
        var clicks = new FunctionalDrawer.Activations();
        var left = new com.gtnhrts.world.BlockPos3(1, 2, 3);
        var right = left.offset(1, 0, 0);
        clicks.update(100);
        assertTrue(clicks.ready(left));
        clicks.sent(left);
        assertFalse(clicks.ready(left));
        assertTrue(clicks.ready(right));
        clicks.update(120);
        clicks.sent(right);
        clicks.update(140);
        assertTrue(clicks.ready(left));
        assertFalse(clicks.ready(right));
        clicks.update(160);
        assertTrue(clicks.ready(right));
    }

    @Test void repeatedDepositNeedsTwoFreshServerSamplesBeyondTheSweepWindowEvenUnderLag() {
        var guard = new FunctionalDrawer.RepeatGuard(100);
        assertFalse(guard.elapsed(Long.MIN_VALUE));
        assertFalse(guard.elapsed(100));
        assertFalse(guard.elapsed(120));
        for (int i = 0; i < 80; i++) assertFalse(guard.elapsed(120));
        assertFalse(guard.elapsed(130));
        assertTrue(guard.elapsed(131));
        assertFalse(guard.elapsed(3));
        assertTrue(guard.elapsed(23));
    }

    @Test void recognizePhysicalFacesWithoutTreatingRoutedSlotsAsLocalStock() {
        for (String face : List.of("WoodDrawerTile", "FramedDrawerTile", "EnderDrawerTile", "compact.CompactingDrawerTile"))
            assertTrue(FunctionalDrawer.itemFace(TILE + face));
        for (String proxy : List.of("controller.StorageControllerTile", "controller.ControllerExtensionTile", "AdaptiveDrawerTile")) {
            assertTrue(FunctionalDrawer.networkView(TILE + proxy));
            assertFalse(FunctionalDrawer.itemFace(TILE + proxy));
        }
        assertFalse(FunctionalDrawer.itemFace("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers"));
        assertFalse(FunctionalDrawer.itemFace("mcp.mobius.betterbarrels.common.blocks.TileEntityBarrel"));
    }

    @Test void emptyLockedFilterIsNotFreeAndExactTagBeatsAnUnassignedSlot() {
        var tagged = new ItemStack(item, 1, 5);
        tagged.setTagCompound(new NBTTagCompound());
        tagged.getTagCompound().setString("part", "wire");
        Slot open = new Slot(0, null, 0, 512, false);
        Slot filter = new Slot(1, tagged, 0, 512, true);
        Slot locked = new Slot(2, null, 0, 512, true);
        Slot full = new Slot(3, new ItemStack(item, 1, 3), 512, 512, false);
        var view = new View(List.of(open, filter, locked, full), false, false, false);
        assertEquals(1, view.freeSlots());
        assertEquals(0, filter.count());
        assertSame(filter, view.destination(tagged.copy()));
        assertSame(open, view.destination(new ItemStack(item, 1, 5)));
        assertSame(open, view.destination(new ItemStack(item, 1, 3)));
        var onlyLocked = new View(List.of(filter, locked), false, false, false);
        assertNull(onlyLocked.destination(new ItemStack(item, 1, 5)));
        var different = tagged.copy();
        different.getTagCompound().setString("part", "cable");
        assertNull(onlyLocked.destination(different));
        assertEquals(0, onlyLocked.freeSlots());
    }

    @Test void neverSendOverflowOrConfigureCompactingViewsAndKeepExactLargeBalances() {
        var sample = new ItemStack(item);
        var big = new Slot(0, sample, Long.MAX_VALUE - 2, Long.MAX_VALUE, false);
        assertEquals(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, big.count());
        assertEquals(Long.MAX_VALUE - 2, big.amount());
        var view = new View(List.of(big), false, false, false);
        assertNull(view.destination(new ItemStack(item, 3)));
        assertSame(big, view.destination(new ItemStack(item, 2)));
        assertNull(new View(List.of(big), false, true, false).destination(sample));
        assertNull(new View(List.of(big), true, false, false).destination(sample));
        assertNull(new View(List.of(new Slot(0, null, 0, 512, false)), false, false, true).destination(sample));
    }
}
