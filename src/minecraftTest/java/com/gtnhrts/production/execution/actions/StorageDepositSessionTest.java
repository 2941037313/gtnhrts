package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.RecordedTransfer;
import com.gtnhrts.production.scheduling.policy.StorageFullGuardPolicy;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 验证 {@link StorageDepositAction} 在 {@link ContainerInteractionSession} 驱动下的完整存仓生命周期与异常保护。 */
class StorageDepositSessionTest {
    private static final BlockPos3 CHEST_POS = new BlockPos3(10, 64, 12);

    private final Minecraft mc = mock(Minecraft.class);
    private final WorldClient world = mock(WorldClient.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic chestInv = new InventoryBasic("deposit_box", false, 27);
    private ContainerChest window = new ContainerChest(bag, chestInv);
    private final TileEntityChest tile = mock(TileEntityChest.class);
    private final ClickReceipts receipts = ClickReceipts.live();
    private short txId;

    @BeforeEach
    void setUp() {
        receipts.reset();
        mc.thePlayer = player;
        mc.theWorld = world;
        player.inventory = bag;
        player.openContainer = window;
        window.windowId = 9;
        when(mc.getNetHandler()).thenReturn(link);
        when(world.getTileEntity(CHEST_POS.x, CHEST_POS.y, CHEST_POS.z)).thenReturn(tile);
        when(tile.isInvalid()).thenReturn(false);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(9), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            ItemStack result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, 9, slot, button, mode, ++txId);
            return result;
        });
        ClickReceipts.enterDispatch();
    }

    @AfterEach
    void tearDown() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
    }

    private static final class TestRuntime implements ContainerInteractionSession.RuntimeBridge {
        boolean windowValid = true;
        boolean closedCalled = false;

        @Override public boolean isWindowStillValid(Minecraft mc, Container expected) { return windowValid; }
        @Override public boolean isWaitingWindowSync(Container window) { return false; }
        @Override public boolean hasUnsettledReceipts() { return ClickReceipts.live().unsettled(); }
        @Override public boolean hasCursorItem(Minecraft mc) { return mc.thePlayer.inventory.getItemStack() != null; }
        @Override public boolean tickClicks(Minecraft mc, GuiClickDriver clicks) { return clicks.tick(mc); }
        @Override public void closeWindowSafely(Minecraft mc) { closedCalled = true; }
    }

    private IBlockOpener instantOpener(Container opened) {
        return new IBlockOpener() {
            @Override public Status tick(Minecraft mc) { return Status.OPENED; }
            @Override public Container openedContainer(Minecraft mc) { return opened; }
            @Override public InteractionFailure failure() { return null; }
            @Override public String failureDetail() { return ""; }
            @Override public String statusText() { return "open chest"; }
        };
    }

    private void finishDeposit(StorageDepositAction action) {
        IExecutionStep.Status finalStatus = IExecutionStep.Status.RUNNING;
        for (int tick = 0; tick < 80 && finalStatus == IExecutionStep.Status.RUNNING; tick++) {
            short before = txId;
            finalStatus = action.tick(mc);
            while (before < txId) {
                receipts.confirmed(link, 9, ++before, true);
            }
            if (receipts.unsettled()) {
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 9));
                receipts.reset();
            }
        }

        assertEquals(IExecutionStep.Status.DONE, finalStatus, "Expected DONE, failure=" + action.getFailureReason());
    }

    @Test void stowSurplusBeforeOrdinaryStockOrNextIngredient() {
        var rutile = new Item();
        var spare = new Item();
        var salt = new Item();
        bag.setInventorySlotContents(9, new ItemStack(rutile, 64));
        bag.setInventorySlotContents(10, new ItemStack(spare, 64));
        bag.setInventorySlotContents(11, new ItemStack(salt, 64));
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 34, instantOpener(window), new TestRuntime());
        action.rankOffload(s -> s.getItem() == salt ? -1 : s.getItem() == rutile ? 1 : 0);
        finishDeposit(action);
        assertNull(bag.getStackInSlot(11));
        assertSame(salt, chestInv.getStackInSlot(0).getItem());
        assertEquals(64, bag.getStackInSlot(9).stackSize);
        assertEquals(64, bag.getStackInSlot(10).stackSize);
    }

    @Test void aRefusedSourceClickDoesNotBlacklistTheOnlyFreeChestSlot() {
        // 先切到逐次确认，让拒绝发生在拿起物品之后、点击唯一空格之前。
        var previous = new Object();
        for (short id = 1; id <= 2; id++) {
            receipts.beginOverlay(link, previous, 7);
            receipts.sent(link, 7, 1, 0, 0, id);
            assertTrue(receipts.endOverlay());
            for (int i = 0; i < 8; i++) assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, previous, 7));
            receipts.confirmed(link, 7, id, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, previous, 7));
            receipts.reset();
        }
        var item = new Item();
        bag.setInventorySlotContents(9, new ItemStack(item, 16));
        for (int i = 1; i < 27; i++) chestInv.setInventorySlotContents(i, new ItemStack(item, 64));
        // 快捷移动未生效，转入直接搬运。
        doAnswer(call -> {
            receipts.sent(link, 9, 27, 0, 1, ++txId);
            return null;
        }).when(mc.playerController).windowClick(eq(9), eq(27), eq(0), eq(1), same(player));
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 36, instantOpener(window), new TestRuntime());
        for (int i = 0; i < 40 && txId < 2; i++) {
            short before = txId;
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
            if (before == 0 && txId == 1) {
                receipts.confirmed(link, 9, txId, true);
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 9));
                receipts.reset();
            }
        }
        assertEquals(2, txId);
        assertNotNull(bag.getItemStack());
        receipts.confirmed(link, 9, txId, false);
        window.slotClick(27, 0, 0, player);
        receipts.windowApplied(link, window, 9);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 9));
        assertTrue(action.reconcileRejected(mc));
        receipts.reset();
        assertEquals(0, action.getDepositedCount());
        finishDeposit(action);
        assertNull(bag.getItemStack());
        assertNull(bag.getStackInSlot(9));
        assertEquals(16, chestInv.getStackInSlot(0).stackSize);
        assertEquals(1, action.getDepositedCount());
    }

    @Test void duplicateAndWornToolsStayInTheirSlotsEvenWithoutAnOrder() {
        Item tool = new Item().setMaxStackSize(1).setMaxDamage(128);
        var fresh = new ItemStack(tool, 1, 0);
        var worn = new ItemStack(tool, 1, 127);
        bag.setInventorySlotContents(11, fresh);
        bag.setInventorySlotContents(16, worn);
        assertTrue(StorageDepositAction.EvictionPolicy.protectedTool(fresh));
        assertTrue(StorageDepositAction.EvictionPolicy.protectedTool(worn));
        Item cobble = new Item();
        bag.setInventorySlotContents(23, new ItemStack(cobble, 64));
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 34, instantOpener(window), new TestRuntime());
        finishDeposit(action);
        assertEquals(1, action.getDepositedCount());
        assertSame(cobble, chestInv.getStackInSlot(0).getItem());
        assertSame(fresh, bag.mainInventory[11]);
        assertSame(worn, bag.mainInventory[16]);

        var again = new StorageDepositAction(CHEST_POS, Set.of(ItemKeyAdapter.fromStack(fresh)), 34,
                instantOpener(window), new TestRuntime());
        finishDeposit(again);
        assertEquals(0, again.getDepositedCount());
        assertSame(fresh, bag.mainInventory[11]);
        assertSame(worn, bag.mainInventory[16]);
    }

    @Test void reservedEmptyHotbarCannotSatisfyTheFourthFreeSlot() throws Exception {
        Item material = new Item();
        for (int i = 0; i < 33; i++) bag.setInventorySlotContents(i, new ItemStack(material, 1));
        Item spare = new Item();
        bag.setInventorySlotContents(26, new ItemStack(spare, 1));
        var hotbar = Class.forName("com.gtnhrts.production.execution.ProductionHotbar");
        var begin = hotbar.getDeclaredMethod("beginStep", Minecraft.class);
        var forget = hotbar.getDeclaredMethod("forget");
        begin.setAccessible(true);
        forget.setAccessible(true);
        try {
            begin.invoke(null, mc);
            bag.setInventorySlotContents(0, null);
            int free = ProductionInventory.freeSlots(mc);
            assertEquals(3, free);
            int target = StorageFullGuardPolicy.depositTarget(free, 1, 5);
            var action = new StorageDepositAction(CHEST_POS, Set.of(), target, instantOpener(window), new TestRuntime());
            action.protectBorrowedTools(stack -> stack.getItem() == material);
            finishDeposit(action);
            assertEquals(1, action.getDepositedCount());
            assertNull(bag.mainInventory[26]);
            assertSame(spare, chestInv.getStackInSlot(0).getItem());
            assertEquals(4, ProductionInventory.freeSlots(mc));
            assertTrue(action.sessionResult().hasAnyPhysicalTransfer());
        } finally {
            forget.invoke(null);
        }
    }

    @Test
    void sessionDrivesEndToEndChestDepositAndClosesCleanly() {
        // Fill bag with 10 stacks of an unprotected stackable item (targetFreeSlots = 30 -> needs to deposit at least 4 slots)
        Item cobble = new Item();
        for (int i = 9; i < 19; i++) {
            bag.setInventorySlotContents(i, new ItemStack(cobble, 64));
        }

        var runtime = new TestRuntime();
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30, instantOpener(window), runtime);
        assertEquals(ContainerInteractionSession.Phase.OPENING, action.sessionPhase());

        var transfers = RecordedTransfer.capture(() -> finishDeposit(action));
        String key = ItemKeyAdapter.fromStack(chestInv.getStackInSlot(0)).canonicalKey();
        assertEquals(Collections.nCopies(action.getDepositedCount(), new RecordedTransfer("DEPOSIT", key, 64, "item")), transfers);
        assertEquals(ContainerInteractionSession.Phase.FINISHED, action.sessionPhase());
        assertTrue(runtime.closedCalled, "Session must close container safely on completion");
        assertTrue(action.getDepositedCount() >= 4, "Should deposit at least 4 stacks to reach 30 free slots, got " + action.getDepositedCount());
        int inChest = 0;
        for (int i = 0; i < chestInv.getSizeInventory(); i++) {
            ItemStack st = chestInv.getStackInSlot(i);
            if (st != null) inChest += st.stackSize;
        }
        assertTrue(action.sessionResult().hasAnyPhysicalTransfer());
        assertEquals(inChest, action.sessionResult().itemsPutIntoTarget().values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(action.getDepositedCount() * 64, inChest);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false", "false,false", "true,true"})
    void missingClosingSnapshotNeverDiscardsOtherMaterials(boolean deposit, boolean recorded) {
        if (deposit) bag.setInventorySlotContents(9, new ItemStack(new Item(), 10));
        var registry = mock(StationRegistry.class);
        try (var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS)) {
            stores.when(StationRegistry::get).thenReturn(registry);
            when(registry.recordOpenStorageContainer(CHEST_POS, window)).thenReturn(recorded);
            var action = new StorageDepositAction(CHEST_POS, Set.of(), 36, instantOpener(window), new TestRuntime());
            finishDeposit(action);
            assertEquals(deposit ? 1 : 0, action.getDepositedCount());
            var order = inOrder(registry);
            if (deposit) {
                order.verify(registry).pendingStorageMove(eq(CHEST_POS), any());
                order.verify(registry).rememberMove(eq(CHEST_POS), any(), eq(10), eq(false));
                order.verify(registry).recordOpenStorageContainer(CHEST_POS, window);
            }
            verify(registry, never()).invalidateStorageSnapshot(CHEST_POS);
        }
    }

    @Test void lidUpdateWhileDepositIsPendingKeepsTheSameWindowAndReceipt() {
        var original = barrel();
        window = new ganymedes01.etfuturum.inventory.ContainerChestGeneric(bag, original);
        player.openContainer = window;
        window.windowId = 9;
        com.gtnhrts.interaction.window.ChestWindowSync.applied(window, 9, window.inventorySlots.size());
        var item = new Item();
        for (int i = 9; i < 19; i++) bag.setInventorySlotContents(i, new ItemStack(item, 64));
        var runtime = new TestRuntime();
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30, instantOpener(window), runtime);
        var state = IExecutionStep.Status.RUNNING;
        for (int tick = 0; tick < 80 && state == IExecutionStep.Status.RUNNING; tick++) {
            short before = txId;
            state = action.tick(mc);
            if (before == 0 && txId > 0) {
                original.invalidate();
                when(world.getBlockMetadata(CHEST_POS.x, CHEST_POS.y, CHEST_POS.z)).thenReturn(8);
                barrel();
            }
            while (before < txId) receipts.confirmed(link, 9, ++before, true);
            if (receipts.unsettled()) {
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 9));
                receipts.reset();
            }
        }
        assertEquals(IExecutionStep.Status.DONE, state, action.getFailureReason());
        assertTrue(runtime.closedCalled);
        assertTrue(action.getDepositedCount() >= 4);
    }

    private ganymedes01.etfuturum.tileentities.TileEntityBarrel barrel() {
        var barrel = new ganymedes01.etfuturum.tileentities.TileEntityBarrel();
        barrel.setWorldObj(world);
        barrel.xCoord = CHEST_POS.x;
        barrel.yCoord = CHEST_POS.y;
        barrel.zCoord = CHEST_POS.z;
        when(world.blockExists(CHEST_POS.x, CHEST_POS.y, CHEST_POS.z)).thenReturn(true);
        when(world.getTileEntity(CHEST_POS.x, CHEST_POS.y, CHEST_POS.z)).thenReturn(barrel);
        return barrel;
    }

    @Test
    void openerFailurePropagatesCleanlyWithoutClosingOrHolding() {
        IBlockOpener failingOpener = new IBlockOpener() {
            @Override public Status tick(Minecraft mc) { return Status.FAILED; }
            @Override public Container openedContainer(Minecraft mc) { return null; }
            @Override public InteractionFailure failure() { return InteractionFailure.APPROACH_UNREACHABLE; }
            @Override public String failureDetail() { return "无法到达箱子"; }
            @Override public String statusText() { return "walking"; }
        };

        var runtime = new TestRuntime();
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30, failingOpener, runtime);
        assertEquals(IExecutionStep.Status.FAILED, action.tick(mc));
        assertEquals("无法到达箱子", action.getFailureReason());
        assertFalse(runtime.closedCalled);
    }

    @Test
    void windowReplacedMidDepositThrowsClickReceiptsHoldWithoutClosing() {
        Item cobble = new Item();
        for (int i = 9; i < 19; i++) {
            bag.setInventorySlotContents(i, new ItemStack(cobble, 64));
        }

        var runtime = new TestRuntime();
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30, instantOpener(window), runtime);

        // Advance until first click is dispatched so action.hasPendingTransfer() is true
        for (int tick = 0; tick < 10 && !action.hasPendingTransfer(); tick++) {
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
            short before = txId;
            while (before > 0 && receipts.unsettled()) {
                receipts.confirmed(link, 9, before, true);
                receipts.poll(link, window, 9);
                receipts.reset();
            }
        }
        assertTrue(action.hasPendingTransfer(), "Deposit should have pending transfer after queuing first click");

        // Simulate window unexpectedly changing while transfer is pending
        runtime.windowValid = false;
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        assertFalse(runtime.closedCalled, "Must not auto-close uncertain window");
    }

    @Test void failureKeepsOnlyAlreadyConfirmedDeposits() {
        Item item = new Item();
        for (int i = 9; i < 19; i++) bag.setInventorySlotContents(i, new ItemStack(item, 64));
        var runtime = new TestRuntime();
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30, instantOpener(window), runtime);
        var transfers = RecordedTransfer.capture(() -> {
            for (int tick = 0; tick < 30 && action.getDepositedCount() == 0; tick++) {
                assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
                if (receipts.unsettled()) {
                    receipts.confirmed(link, 9, txId, true);
                    assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 9));
                    receipts.reset();
                }
            }
            assertEquals(1, action.getDepositedCount());
            runtime.windowValid = false;
            assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        });
        String key = ItemKeyAdapter.fromStack(chestInv.getStackInSlot(0)).canonicalKey();
        assertEquals(List.of(new RecordedTransfer("DEPOSIT", key, 64, "item")), transfers);
        assertFalse(action.sessionResult().isOk());
        assertEquals(64, action.sessionResult().itemsPutIntoTarget().values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test void cancelBeforeDepositOpensDoesNotCloseAnUnrelatedContainer() {
        var action = new StorageDepositAction(CHEST_POS, Set.of(), 30);
        action.cancel(mc);
        verify(player, never()).closeScreen();
    }
}
