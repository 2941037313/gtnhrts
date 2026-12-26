package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCraftResult;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HeadlessPaperCraftTest {
    private final Item material = new Item() {{ setHasSubtypes(true); }};
    private final Item empty = new Item();
    private final Item water = new Item() {{ setHasSubtypes(true); setMaxStackSize(1); setContainerItem(empty); }};
    private final ItemStack pulp = new ItemStack(material, 32, 1);
    private final ItemStack bucket = new ItemStack(water, 1, 2);
    private final ItemStack paper = new ItemStack(material, 2, 3);

    /** 用原版槽位执行逐格点击。只替代整合包配方和服务器的 Shift 取货。 */
    private class Table extends Container {
        private final InventoryCrafting grid = new InventoryCrafting(this, 3, 3);
        private int crafts;

        Table(EntityPlayer player) {
            windowId = 7;
            addSlotToContainer(new SlotCrafting(player, grid, new InventoryCraftResult(), 0, 0, 0));
            for (int i = 0; i < 9; i++) addSlotToContainer(new Slot(grid, i, 0, 0));
            for (int i = 9; i < 18; i++) addSlotToContainer(new Slot(player.inventory, i, 0, 0));
        }

        @Override public boolean canInteractWith(EntityPlayer player) { return true; }

        @Override public ItemStack slotClick(int index, int button, int mode, EntityPlayer player) {
            if (index != 0) return super.slotClick(index, button, mode, player);
            assertEquals(1, mode);
            assertTrue(getSlot(0).getHasStack());
            for (int i = 0; i < 9; i++) assertTrue((i == 4 ? bucket : pulp).isItemEqual(grid.decrStackSize(i, 1)));
            grid.setInventorySlotContents(4, new ItemStack(empty));
            player.inventory.mainInventory[9].stackSize += 2;
            crafts++;
            return paper.copy();
        }

        void updatePreview() {
            boolean ready = true;
            for (int i = 0; i < 9; i++) {
                ItemStack stack = grid.getStackInSlot(i);
                ready &= stack != null && (i == 4 ? bucket : pulp).isItemEqual(stack);
            }
            getSlot(0).putStack(ready ? paper.copy() : null);
        }
    }

    @Test void manualFillReclaimsEveryBucketBeforeHandingTheWindowToTheNextStage() {
        craftFourTimes(false);
    }

    @Test void interruptedThirdFillKeepsTheFirstTwoCraftsAndReturnsAllBuckets() {
        craftFourTimes(true);
    }

    private void craftFourTimes(boolean interrupt) {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        bag.mainInventory[9] = new ItemStack(material, 3, 3);
        bag.mainInventory[10] = pulp.copy();
        for (int i = 11; i <= 14; i++) bag.mainInventory[i] = bucket.copy();
        var window = new Table(mc.thePlayer);
        mc.thePlayer.openContainer = window;
        var gui = mock(GuiCrafting.class);
        gui.inventorySlots = window;
        mc.currentScreen = gui;
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        var receipts = ClickReceipts.live();
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(mc.thePlayer)))
                .thenAnswer(call -> {
                    int n = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
                    var result = window.slotClick(n, button, mode, mc.thePlayer);
                    if (ClickReceipts.dispatching()) receipts.sent(link, 7, n, button, mode, (short) 1);
                    return result;
                });

        var wood = IngredientSpec.consumed(ItemKeyAdapter.fromStack(pulp), 1);
        var filled = IngredientSpec.consumed(ItemKeyAdapter.fromStack(bucket), 1);
        var recipe = new RecipeStep("paper", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(ItemKeyAdapter.fromStack(pulp), 8), filled),
                List.of(wood, wood, wood, wood, filled, wood, wood, wood, wood), true, ItemKeyAdapter.fromStack(paper), 2, List.of());
        var station = WorldStation.craftingStation(new BlockPos3(1, 64, 3), "Table");
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 4, 8,
                Map.of(ItemKeyAdapter.fromStack(pulp), 32, ItemKeyAdapter.fromStack(bucket), 4), List.of());
        var craft = new CraftStationAction(stage, true, true);
        var status = RUNNING;
        boolean recovered = false;
        for (int tick = 0; tick < 300 && status == RUNNING; tick++) {
            window.updatePreview();
            status = craft.tick(mc);
            if (interrupt && !recovered && window.crafts == 2 && craft.confirmedOutput() == 4
                    && window.grid.getStackInSlot(4) != null && bucket.isItemEqual(window.grid.getStackInSlot(4))
                    && bag.getItemStack() == null) {
                // Server correction after the third water bucket was picked up but
                // before it landed in the middle. Leave all eight stacks of pulp alone.
                window.slotClick(5, 0, 0, mc.thePlayer);
                assertTrue(bucket.isItemEqual(bag.getItemStack()));
                var recovery = craft.recoverCursor(mc);
                assertNotNull(recovery, craft.diagnosticDetail());
                try {
                    ClickReceipts.enterDispatch();
                    assertFalse(recovery.tick(mc));
                    receipts.confirmed(link, 7, (short) 1, true);
                    assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
                    receipts.reset();
                    assertTrue(recovery.tick(mc));
                    assertNull(bag.getItemStack());
                    recovered = true;
                } finally {
                    ClickReceipts.leaveDispatch();
                    receipts.reset();
                }
            }
            if (window.grid.getStackInSlot(4) != null) assertFalse(craft.canHandOff(mc));
        }
        assertEquals(interrupt, recovered);
        assertEquals(DONE, status, craft.getFailureReason() + " " + craft.diagnosticDetail());
        assertEquals(4, window.crafts);
        assertEquals(8, craft.confirmedOutput());
        assertEquals(11, bag.mainInventory[9].stackSize);
        assertNull(bag.getItemStack());
        int returned = 0;
        for (ItemStack stack : bag.mainInventory) if (stack != null && stack.getItem() == empty) returned += stack.stackSize;
        assertEquals(4, returned);
        assertTrue(craft.canHandOff(mc));
        var next = new CraftStationAction(stage, true, false);
        next.continueWindow(mc, craft);
        assertEquals(RUNNING, next.tick(mc));
        assertEquals(0, next.confirmedOutput());
    }
}
