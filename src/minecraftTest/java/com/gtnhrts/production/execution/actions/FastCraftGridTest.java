package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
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

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FastCraftGridTest {
    private final Item item = new Item() {{ setHasSubtypes(true); }};
    private final ItemStack output = new ItemStack(item, 1, 3);
    private final WorldStation table = WorldStation.craftingStation(new BlockPos3(1, 64, 2), "Table");
    private final Minecraft mc = mock(Minecraft.class);
    private final InventoryPlayer bag;
    private final Table window;
    private short clicks;

    private class Table extends Container {
        final InventoryCrafting grid = new InventoryCrafting(this, 3, 3);
        int shifts;

        Table(EntityPlayer p) {
            windowId = 8;
            addSlotToContainer(new SlotCrafting(p, grid, new InventoryCraftResult(), 0, 0, 0));
            for (int i = 0; i < 9; i++) addSlotToContainer(new Slot(grid, i, 0, 0));
            for (int i = 9; i < 27; i++) addSlotToContainer(new Slot(bag, i, 0, 0));
        }

        @Override public boolean canInteractWith(EntityPlayer player) { return true; }

        @Override public ItemStack slotClick(int index, int button, int mode, EntityPlayer player) {
            assertTrue(index >= 0);
            if (index != 0) return super.slotClick(index, button, mode, player);
            assertEquals(1, mode);
            assertTrue(output.isItemEqual(getSlot(0).getStack()));
            int amount = grid.getStackInSlot(0).stackSize;
            for (int i = 0; i < 9; i++) {
                if (i == 4) assertNull(grid.getStackInSlot(i));
                else {
                    var input = grid.decrStackSize(i, amount);
                    assertEquals(1, input.getItemDamage());
                    assertEquals(amount, input.stackSize);
                }
            }
            getSlot(0).putStack(null);
            bag.mainInventory[20] = new ItemStack(item, amount, 3);
            shifts++;
            return output.copy();
        }
    }

    FastCraftGridTest() {
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        window = new Table(mc.thePlayer);
        mc.thePlayer.openContainer = window;
        var gui = mock(GuiCrafting.class);
        gui.inventorySlots = window;
        mc.currentScreen = gui;
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(8), anyInt(), anyInt(), anyInt(), same(mc.thePlayer)))
                .thenAnswer(call -> {
                    int index = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
                    var result = window.slotClick(index, button, mode, mc.thePlayer);
                    ++clicks;
                    if (ClickReceipts.dispatching())
                        ClickReceipts.live().sent(mc.getNetHandler(), 8, index, button, mode, clicks);
                    return result;
                });
    }

    private CraftStationAction furnaceAction() {
        for (int i = 9; i < 17; i++) bag.mainInventory[i] = new ItemStack(item, 64, 1);
        var input = ItemKeyAdapter.fromStack(bag.mainInventory[9]);
        var stone = IngredientSpec.consumed(input, 1);
        var recipe = new RecipeStep("furnace", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(input, 8)),
                Arrays.asList(stone, stone, stone, stone, null, stone, stone, stone, stone),
                true, ItemKeyAdapter.fromStack(output), 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, table, 64, 64, Map.of(input, 512), List.of());
        return new CraftStationAction(stage, true, true);
    }

    @Test void oneConfirmedFillAndOneConfirmedShiftCraftAStackOfFurnaces() {
        var action = furnaceAction();
        var receipts = ClickReceipts.live();
        receipts.reset();
        ClickReceipts.enterDispatch();
        try {
            assertEquals(RUNNING, action.tick(mc));
            assertEquals(16, clicks);
            assertEquals(0, action.confirmedOutput());
            for (short i = 1; i <= 15; i++) receipts.confirmed(mc.getNetHandler(), 8, i, true);
            assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(mc.getNetHandler(), window, 8));
            receipts.confirmed(mc.getNetHandler(), 8, clicks, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), window, 8));
            receipts.reset();
            window.getSlot(0).putStack(output.copy());
            assertEquals(RUNNING, action.tick(mc));
            assertEquals(17, clicks);
            assertEquals(0, action.confirmedOutput());
            assertFalse(action.canHandOff(mc));
            receipts.confirmed(mc.getNetHandler(), 8, clicks, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), window, 8));
            receipts.reset();
            assertEquals(DONE, action.tick(mc));
            assertEquals(64, action.confirmedOutput());
            assertEquals(64, bag.mainInventory[20].stackSize);
            assertEquals(1, window.shifts);
            assertTrue(action.canHandOff(mc));
            assertNull(bag.getItemStack());
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }

    @Test void rendererAddingEmptyTagsBetweenClicksDoesNotInterruptAStackOfFurnaces() throws Exception {
        var action = slowFill();
        bag.mainInventory[10].setTagCompound(new net.minecraft.nbt.NBTTagCompound());
        assertEquals(RUNNING, action.tick(mc));
        assertNull(bag.getItemStack());
        window.grid.getStackInSlot(0).setTagCompound(new net.minecraft.nbt.NBTTagCompound());
        for (int i = 0; i < 50 && clicks < 16; i++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(16, clicks);
        assertNull(bag.getItemStack());
        window.getSlot(0).putStack(output.copy());
        assertEquals(RUNNING, action.tick(mc));
        bag.mainInventory[20].setTagCompound(new net.minecraft.nbt.NBTTagCompound());
        var result = RUNNING;
        for (int i = 0; i < 12 && result == RUNNING; i++) result = action.tick(mc);
        assertEquals(DONE, result);
        assertEquals(64, action.confirmedOutput());
        assertEquals(1, window.shifts);
        assertNull(bag.getItemStack());
    }

    @Test void actualIngredientChangesStillStopTheBatchBeforeTheNextClick() throws Exception {
        var action = slowFill();
        bag.mainInventory[10].setStackDisplayName("different");
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        assertEquals(1, clicks);
        assertEquals(64, bag.getItemStack().stackSize);
        assertNull(window.grid.getStackInSlot(0));
    }

    private CraftStationAction slowFill() throws Exception {
        var action = furnaceAction();
        var field = CraftStationAction.class.getDeclaredField("clicker");
        field.setAccessible(true);
        ((GuiClickDriver) field.get(action)).setFastBurstEnabled(false);
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(1, clicks);
        assertEquals(64, bag.getItemStack().stackSize);
        return action;
    }

    @Test void vanillaDragHalvesAndRemaindersPreserveExactQuantities() {
        var slots = ContainerSlotAdapter.inspect(window, table, null);
        var driver = new GuiClickDriver();
        driver.setFastBurstEnabled(true);
        for (int n : new int[]{1, 7, 16, 31, 48, 63, 64}) {
            for (int cells = 1; cells <= Math.min(n, 9); cells++) {
                for (int amount = 1; amount <= n / cells; amount++) {
                    bag.mainInventory[9] = new ItemStack(item, n, 1);
                    clicks = 0;
                    assertEquals(cells * amount, driver.enqueueMultiSlotDistribute(window, slots.playerSlots.get(0),
                            slots.craftGridSlots.subList(0, cells), amount));
                    for (int tick = 0; !driver.isIdle() && tick < 100; tick++) driver.tick(mc);
                    assertTrue(driver.isIdle());
                    assertNull(bag.getItemStack());
                    if (cells == 8 && n == 64 && amount == 8) assertEquals(11, clicks);
                    for (int i = 0; i < cells; i++) {
                        assertEquals(amount, window.grid.getStackInSlot(i).stackSize, n + "/" + cells + "/" + amount);
                        window.grid.setInventorySlotContents(i, null);
                    }
                    assertEquals(n - cells * amount, bag.mainInventory[9] == null ? 0 : bag.mainInventory[9].stackSize);
                }
            }
        }
    }

    @Test void onlyUsesEmptyCellsAndEligibleStacks() {
        var slots = ContainerSlotAdapter.inspect(window, table, null);
        var stack = bag.mainInventory[9] = new ItemStack(item, 10, 1);
        var spec = IngredientSpec.consumed(ItemKeyAdapter.fromStack(stack), 1);
        var pattern = new IngredientSpec[9];
        pattern[0] = pattern[1] = spec;
        assertEquals(5, CraftGridFill.plan(slots, pattern, 10).batches());
        assertEquals(2, CraftGridFill.plan(slots, pattern, 2).batches());
        window.grid.setInventorySlotContents(7, stack.copy());
        assertNull(CraftGridFill.plan(slots, pattern, 10));
        window.grid.setInventorySlotContents(7, null);
        stack.setStackDisplayName("named");
        assertNull(CraftGridFill.plan(slots, pattern, 10));
    }
}
