package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InventoryReturnSyncTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final ContainerPlayer grid = new ContainerPlayer(bag, false, player) {
        @Override public void onCraftMatrixChanged(IInventory inventory) {} // 只走到填格，跳过配方注册表。
    };
    private final ItemStack mortar = new ItemStack(new Item() {{ setHasSubtypes(true); setMaxStackSize(1); }}, 1, 24);
    private final ItemStack clay = new ItemStack(new Item() {{ setHasSubtypes(true); }}, 1, 2);
    private final ClickReceipts receipts = ClickReceipts.live();
    private short action;

    @AfterEach void reset() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
    }

    private ContainerChest openChest() {
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = player;
        player.inventory = bag;
        player.inventoryContainer = grid;
        var chest = new ContainerChest(bag, new InventoryBasic("tools", false, 54));
        player.openContainer = chest;
        chest.windowId = 55;
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int window = call.getArgument(0), slot = call.getArgument(1);
            int button = call.getArgument(2), mode = call.getArgument(3);
            assertEquals(window, player.openContainer.windowId);
            var result = player.openContainer.slotClick(slot, button, mode, player);
            receipts.sent(null, window, slot, button, mode, ++action);
            receipts.confirmed(null, window, action, true);
            return result;
        });
        ClickReceipts.enterDispatch();
        return chest;
    }

    private void fetch(int source) {
        var chest = openChest();
        chest.getSlot(1).putStack(mortar.copy());
        bag.mainInventory[10] = clay.copy();
        // 原版箱子 Shift 从快捷栏末尾开始反向搜索空槽。
        for (int i = 44; i > source; i--) grid.getSlot(i).putStack(new ItemStack(clay.getItem(), 64, 3));
        var fetch = new GuiClickDriver();
        fetch.enqueueShiftClick(chest, 1);
        assertTrue(fetch.tick(mc));
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, chest, 55));
        receipts.reset();
        assertTrue(mortar.isItemEqual(grid.getSlot(source).getStack()));
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        player.openContainer = new RtsDummyContainer();
    }

    private CraftStationAction craft() {
        return craft(false);
    }

    private CraftStationAction craft(boolean materialFirst) {
        var tool = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(mortar)), "Mortar");
        var block = IngredientSpec.consumed(ItemKeyAdapter.fromStack(clay), 1);
        var inputs = materialFirst ? List.of(block, tool) : List.of(tool, block);
        var dust = ItemKeyAdapter.fromStack(new ItemStack(clay.getItem(), 4, 2805));
        var recipe = new RecipeStep("clay", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                inputs, inputs, false, dust, 4, List.of());
        return new CraftStationAction(new ProductionPlan.PlannedStage(0, recipe, null, 1, 4, Map.of(), List.of()));
    }

    @Test void mainInventoryTool() { delayedSlot(27, 3); }
    @Test void hotbarTool() { delayedSlot(43, 5); }

    @Test void aPickupBetweenTwoChestClicksMustBeSyncedBeforeSplittingTheStackInWindowZero() {
        var chest = openChest();
        bag.mainInventory[10] = mortar.copy();
        chest.getSlot(19).putStack(new ItemStack(clay.getItem(), 48, 2));
        var driver = new GuiClickDriver();
        driver.enqueueMoveExact(chest, chest.getSlot(19), chest.getSlotFromInventory(bag, 11), 1);
        assertTrue(driver.tick(mc));
        assertEquals(48, bag.getItemStack().stackSize);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, chest, 55));
        receipts.reset();
        // The second click is a full return to the chest. Neither click touched slot 11.
        bag.mainInventory[11] = new ItemStack(clay.getItem(), 64, 2);
        for (int i = 0; i < 12 && bag.getItemStack() != null; i++) driver.tick(mc);
        assertNull(bag.getItemStack());
        assertEquals(48, chest.getSlot(19).getStack().stackSize);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, chest, 55));
        receipts.reset();
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        player.openContainer = new RtsDummyContainer();
        InventoryReturnSync.slotApplied(grid, 10);
        var order = craft(true);
        for (player.ticksExisted = 1; player.ticksExisted < 6; player.ticksExisted++)
            assertEquals(IExecutionStep.Status.RUNNING, order.tick(mc));
        verify(mc.playerController, never()).windowClick(eq(0), anyInt(), anyInt(), anyInt(), same(player));
        grid.putStackInSlot(11, new ItemStack(clay.getItem(), 64, 2));
        InventoryReturnSync.slotApplied(grid, 11);
        assertFalse(InventoryReturnSync.waiting(player));
        for (; player.ticksExisted < 25 && !grid.getSlot(2).getHasStack(); player.ticksExisted++) {
            if (receipts.unsettled()) {
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, grid, 0));
                receipts.reset();
            }
            assertEquals(IExecutionStep.Status.RUNNING, order.tick(mc));
        }
        assertEquals(63, bag.mainInventory[11].stackSize);
        assertTrue(ClickPrediction.same(clay, grid.getSlot(1).getStack()));
        assertTrue(ClickPrediction.same(mortar, grid.getSlot(2).getStack()));
        assertNull(bag.getItemStack());
    }

    private void delayedSlot(int source, int delay) {
        fetch(source);
        var craft = craft();
        InventoryReturnSync.slotApplied(grid, 10); // 先收到无关槽位。
        for (player.ticksExisted = 1; player.ticksExisted < 30; player.ticksExisted++) {
            if (player.ticksExisted == delay) {
                grid.putStackInSlot(source, mortar.copy()); // 关箱后的窗口 0 S2F
                InventoryReturnSync.slotApplied(grid, source);
            }
            if (receipts.unsettled()) {
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, grid, 0));
                receipts.reset();
            }
            assertEquals(IExecutionStep.Status.RUNNING, craft.tick(mc));
            if (grid.getSlot(1).getHasStack() && grid.getSlot(2).getHasStack()) break;
        }
        assertTrue(player.ticksExisted < delay + 20, craft.diagnosticDetail());
        verify(mc.playerController, times(1)).windowClick(0, source, 0, 0, player);
        assertFalse(grid.getSlot(source).getHasStack());
        assertTrue(mortar.isItemEqual(grid.getSlot(1).getStack()));
        assertTrue(clay.isItemEqual(grid.getSlot(2).getStack()));
        assertNull(bag.getItemStack());
        assertInstanceOf(RtsDummyContainer.class, player.openContainer);
    }

    @Test void aShortExternalWaitNeverReleasesABorrowedHotbarSlot() {
        fetch(43);
        assertTrue(InventoryReturnSync.waitingToOpen(player));
        InventoryReturnSync.slotApplied(new RtsDummyContainer(), 10);
        assertTrue(InventoryReturnSync.waitingToOpen(player));
        InventoryReturnSync.slotApplied(grid, 10);
        assertFalse(InventoryReturnSync.waitingToOpen(player));
        assertTrue(InventoryReturnSync.waiting(player));
        InventoryReturnSync.slotApplied(grid, 43);
        assertFalse(InventoryReturnSync.waiting(player));
    }

    @Test void onlyThisInventoryCanSettleAllSlots() {
        fetch(43);
        InventoryReturnSync.windowApplied(new RtsDummyContainer());
        assertTrue(InventoryReturnSync.waiting(player));
        InventoryReturnSync.windowApplied(grid);
        assertFalse(InventoryReturnSync.waiting(player));
    }

    @Test void onePickupMayTopUpASlotAndStartASecondStackInTheHotbar() {
        var chest = openChest();
        bag.mainInventory[11] = new ItemStack(clay.getItem(), 63, 2);
        InventoryReturnSync.beforeClick(chest, bag);
        bag.mainInventory[11].stackSize++;
        bag.mainInventory[7] = new ItemStack(clay.getItem(), 63, 2);
        InventoryReturnSync.beforeClick(chest, bag); // 归还点击不能覆盖开始取料时的背包。
        InventoryReturnSync.closing(player, chest);
        InventoryReturnSync.slotApplied(grid, 7); // 服务端发的是外部窗口槽号或装备槽，不能解除等待。
        InventoryReturnSync.slotApplied(grid, 11);
        InventoryReturnSync.slotApplied(grid, 11);
        assertTrue(InventoryReturnSync.waiting(player));
        InventoryReturnSync.slotApplied(grid, 43);
        assertFalse(InventoryReturnSync.waiting(player));
    }

    @Test void anUnchangedInventoryDoesNotIntroduceAnExtraDelay() {
        var chest = openChest();
        bag.mainInventory[11] = new ItemStack(clay.getItem(), 63, 2);
        InventoryReturnSync.beforeClick(chest, bag);
        InventoryReturnSync.changed(chest, 11);
        bag.mainInventory[11] = bag.mainInventory[11].copy();
        InventoryReturnSync.closing(player, chest);
        assertFalse(InventoryReturnSync.waiting(player));
    }

    @Test void everyChangedSlotMustArriveEvenIfTheFirstPacketIsRepeated() {
        fetch(43);
        var next = new ContainerChest(bag, new InventoryBasic("next", false, 27));
        next.windowId = 56;
        InventoryReturnSync.changed(next, 7);
        InventoryReturnSync.changed(next, 27);
        InventoryReturnSync.closing(player, next);
        InventoryReturnSync.slotApplied(grid, 43);
        InventoryReturnSync.slotApplied(grid, 43);
        assertTrue(InventoryReturnSync.waiting(player));
        InventoryReturnSync.slotApplied(grid, 27);
        assertFalse(InventoryReturnSync.waiting(player));
    }

    @Test void realTargetChangeAfterPickupStillStopsBeforePlacement() {
        fetch(27);
        InventoryReturnSync.slotApplied(grid, 27);
        var craft = craft();
        for (int i = 0; i < 5 && bag.getItemStack() == null; i++) craft.tick(mc);
        assertTrue(mortar.isItemEqual(bag.getItemStack()));
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(null, grid, 0));
        receipts.reset();
        grid.putStackInSlot(1, clay.copy());
        assertThrows(ClickReceipts.Hold.class, () -> craft.tick(mc));
        verify(mc.playerController, never()).windowClick(0, 1, 0, 0, player);
        assertTrue(clay.isItemEqual(grid.getSlot(1).getStack()));
        assertTrue(mortar.isItemEqual(bag.getItemStack()));
    }

    @Test void missingEchoCannotBlockTheNextCraftForever() {
        fetch(27);
        assertTrue(InventoryReturnSync.waiting(player));
        player.ticksExisted += 10;
        assertFalse(InventoryReturnSync.waiting(player));
        assertNull(bag.getItemStack());
    }
}
