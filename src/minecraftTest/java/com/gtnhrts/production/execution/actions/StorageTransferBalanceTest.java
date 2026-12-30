package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StationRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageTransferBalanceTest {
    @Test void ae2ReturnToleratesOnlyAnEmptyTagAndWaitsForTheNewCount() {
        var cell = new ItemStack(new net.minecraftforge.fluids.ItemFluidContainer(0, 1000));
        var before = new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(new StoredEntry(cell, 8)), 41);
        var receipt = new Ae2WindowCache.ExpectedStock(before);
        var rendered = cell.copy();
        rendered.setTagCompound(new NBTTagCompound());
        receipt.change(rendered, 1);
        assertFalse(receipt.matches(before));
        assertTrue(receipt.matches(new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(new StoredEntry(cell, 9)), 42)));
        rendered.getTagCompound().setString("Fluid", "tin");
        assertFalse(receipt.matches(new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(new StoredEntry(rendered, 9)), 43)));
        assertEquals(0, MachineTransfer.count(rendered, cell));
    }

    private final InventoryPlayer player = new InventoryPlayer(null);
    private final InventoryBasic chest = new InventoryBasic("storage", false, 27);
    private final ContainerChest window = new ContainerChest(player, chest);
    private final List<Slot> contents = List.of(window.getSlot(0), window.getSlot(1));
    private final List<Slot> inventory = List.of(window.getSlot(27), window.getSlot(28));

    @Test void fullHotbarBorrowsUnselectedNonTargetWithoutTreatingToolsAsClickSafe() {
        var stack = new ItemStack(new Item(), 61);
        for (int i = 0; i < 9; ++i) player.mainInventory[i] = new ItemStack(new Item().setMaxStackSize(1));
        player.mainInventory[3] = stack;
        player.mainInventory[7] = new ItemStack(new Item(), 8);
        assertEquals(7, DrawerHand.spare(player.mainInventory, 0, stack));
        assertNotEquals(3, DrawerHand.spare(player.mainInventory, 7, stack));
        var fetch = new StorageFetchAction(new com.gtnhrts.world.BlockPos3(1, 2, 3),
                java.util.Map.of(ItemKey.of("test:salt"), 61));
        fetch.drawerSkipped(com.gtnhrts.compat.StorageDrawerBridge.TakeResult.NO_HAND);
        assertTrue(fetch.canTryOtherStorage());
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
        assertEquals(java.util.Set.of(ItemKey.of("test:salt")), fetch.blockedDrawerKeys());
    }

    @Test void waitForNewOutputAndRecheckToolReplacement() {
        assertTrue(OutputPickup.waitForStack(4, 64, 64, 1));
        assertFalse(OutputPickup.waitForStack(4, 4, 64, 1));
        assertFalse(OutputPickup.waitForStack(4, 64, 64, 40));
        assertTrue(MachineProcessAction.waitCircuitSlot(2));
        assertFalse(MachineProcessAction.waitCircuitSlot(41));
        var mortar = new ItemStack(new Item().setMaxStackSize(1));
        assertTrue(PutItemAction.possibleToolRefill(mortar, mortar.copy(), 0, 1, true));
        assertFalse(PutItemAction.possibleToolRefill(mortar, mortar.copy(), 0, 1, false));
        var other = mortar.copy();
        other.setTagCompound(new NBTTagCompound());
        other.getTagCompound().setInteger("Damage", 9);
        assertFalse(PutItemAction.possibleToolRefill(mortar, other, 0, 1, true));
    }

    @Test void indexedToolUsesMatchTheLastPermittedGridCraft() {
        var counts = new LinkedHashMap<ItemKey, Integer>();
        // 无头测试未启动 Forge 注册表，使用可直接报告空储槽的工具。
        class Tool extends Item implements IFluidContainerItem {
            Tool() { setMaxStackSize(1); }
            public FluidStack getFluid(ItemStack stack) { return null; }
            public int getCapacity(ItemStack stack) { return 1000; }
            public int fill(ItemStack stack, FluidStack fluid, boolean commit) { return 0; }
            public FluidStack drain(ItemStack stack, int amount, boolean commit) { return null; }
        }
        var tool = new ItemStack(new Tool(), 1);
        tool.setTagCompound(new NBTTagCompound());
        var stats = new NBTTagCompound();
        stats.setLong("MaxDamage", 10000);
        stats.setLong("Damage", 9900);
        tool.getTagCompound().setTag("GT.ToolStats", stats);
        StationRegistry.addStackAndContainedFluid(counts, tool, 2);
        assertEquals(2, counts.keySet().iterator().next().remainingCraftUses);
        stats.setLong("Damage", 9999);
        StationRegistry.addStackAndContainedFluid(counts, tool, 1);
        assertEquals(2, counts.values().iterator().next());
    }

    @Test void ae2CanReleaseSpareCarriersButMustWaitForAnUpdatedNetworkCount() {
        assertEquals(3, StorageFetchAction.carrierAllowance(9, 8, 8, 5));
        assertEquals(0, StorageFetchAction.carrierAllowance(9, 9, 8, 5));
        assertEquals(0, StorageFetchAction.carrierAllowance(10, 9, 5, 5));
        assertEquals(0, StorageFetchAction.carrierAllowance(10, 9, 3, 5));
        assertEquals(Integer.MAX_VALUE, StorageFetchAction.carrierAllowance(9, 9, 8, 0));
    }

    @Test void aShiftBetweenTwoPlayerSlotsCannotBeConfirmedAsADeposit() {
        var stack = new ItemStack(new Item(), 6);
        player.setInventorySlotContents(9, stack);
        var receipt = new StorageTransferBalance(window, chest, stack, 6, inventory, contents);
        player.setInventorySlotContents(9, null);
        player.setInventorySlotContents(10, stack);
        assertEquals(0, receipt.moved(window, chest, inventory, contents, false));
        player.setInventorySlotContents(10, null);
        assertEquals(-1, receipt.moved(window, chest, inventory, contents, false));
        chest.setInventorySlotContents(1, stack);
        assertEquals(6, receipt.moved(window, chest, inventory, contents, false));
        assertEquals(-1, receipt.moved(window, new Object(), inventory, contents, false));
    }

    @Test void renderedEmptyCellStillCountsOnTheHotbarButAChangedFluidDoesNot() {
        var cell = new ItemStack(new net.minecraftforge.fluids.ItemFluidContainer(0, 1000));
        chest.setInventorySlotContents(0, cell);
        var hotbar = List.of(window.getSlot(54));
        var receipt = new StorageTransferBalance(window, chest, cell, 1, contents, hotbar);
        chest.setInventorySlotContents(0, null);
        player.setInventorySlotContents(0, cell);
        cell.setTagCompound(new NBTTagCompound());
        assertEquals(1, receipt.moved(window, chest, contents, hotbar, false));
        cell.getTagCompound().setString("Fluid", "ethylene");
        assertEquals(-1, receipt.moved(window, chest, contents, hotbar, false));
        cell.setTagCompound(null);
        cell.stackSize = 2;
        assertEquals(-1, receipt.moved(window, chest, contents, hotbar, false));
    }

    @Test void withdrawalNeedsBothEndsAndSurvivesOnlyAKnownReopen() {
        var stack = new ItemStack(new Item(), 12);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setInteger("type", 1);
        chest.setInventorySlotContents(0, stack);
        var receipt = new StorageTransferBalance(window, chest, stack, 4, contents, inventory);
        var other = stack.copy();
        other.stackSize = 4;
        player.setInventorySlotContents(9, other);
        assertEquals(-1, receipt.moved(window, chest, contents, inventory, false));
        stack.stackSize -= 4;
        other.getTagCompound().setInteger("type", 2);
        assertEquals(-1, receipt.moved(window, chest, contents, inventory, false));
        other.getTagCompound().setInteger("type", 1);
        var reopened = new ContainerChest(player, chest);
        assertEquals(-1, receipt.moved(reopened, chest, contents, inventory, false));
        assertEquals(4, receipt.moved(reopened, chest, contents, inventory, true));
        assertEquals(-1, receipt.moved(reopened, new Object(), contents, inventory, true));
        other.stackSize++;
        stack.stackSize--;
        assertEquals(-1, receipt.moved(reopened, chest, contents, inventory, true));
    }
}
