package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import static com.gtnhrts.interaction.click.ClickReceipts.Outcome.*;
import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MachineRecoveryHarvestReceiptTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic machine = new InventoryBasic("reactor", false, 9);
    private final BlockPos3 pos = new BlockPos3(9, 64, 0);
    private final TileEntity tile = mock(TileEntity.class);
    private final Item cell = new Item();
    private final ItemKey target = ItemKeyAdapter.fromStack(cells(1));
    private final ClickReceipts receipts = ClickReceipts.live();
    private final MockedStatic<Loader> loader = mockStatic(Loader.class);
    private final MockedStatic<StationRegistry> registry = mockStatic(StationRegistry.class);
    private final MockedStatic<GtMachineInspector> gt = mockStatic(GtMachineInspector.class);
    private final MockedConstruction<WalkAndOpenAction> walks = mockConstruction(WalkAndOpenAction.class,
            (walk, context) -> {
                assertEquals(pos, context.arguments().get(0));
                when(walk.tick(mc)).thenReturn(DONE);
            });
    private MachineRecoveryHarvestAction action;
    private ContainerChest window;
    private short transaction;

    private ItemStack cells(int count) { return new ItemStack(cell, count, 30652); }

    @BeforeEach void start() {
        receipts.reset();
        var stations = mock(StationRegistry.class);
        var reactor = WorldStation.gtMachine(pos, "gt.recipe.chemicalreactor", "Reactor", 1, 0, -1);
        registry.when(StationRegistry::get).thenReturn(stations);
        when(stations.getRecoveryStation(pos)).thenReturn(reactor);
        when(stations.getStationAt(pos)).thenReturn(reactor);
        gt.when(() -> GtMachineInspector.inspectSlotLayout(tile))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 1, 1, 1, -1, -1));
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        when(mc.getNetHandler()).thenReturn(link);
        mc.thePlayer = player;
        player.inventory = bag;
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), eq(0), eq(1), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1);
            assertSame(window, player.openContainer);
            assertEquals(window.windowId, (int) call.getArgument(0));
            var result = window.slotClick(slot, 0, 1, player);
            receipts.sent(link, window.windowId, slot, 0, 1, ++transaction);
            return result;
        });
        action = new MachineRecoveryHarvestAction(List.of(pos), target);
        ClickReceipts.enterDispatch();
        running();
        open(57);
    }

    @AfterEach void finish() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
        walks.close();
        gt.close();
        registry.close();
        loader.close();
    }

    private void running() { assertEquals(RUNNING, action.tick(mc), action::getFailureReason); }

    private void open(int number) {
        window = new ContainerChest(bag, machine);
        window.windowId = number;
        player.openContainer = window;
        running();
    }

    private void shift(int slot, int count) {
        int before = transaction;
        machine.setInventorySlotContents(slot, cells(count));
        for (int i = 0; i < 20 && transaction == before; i++) running();
        assertEquals(before + 1, transaction);
        assertNull(machine.getStackInSlot(slot));
    }

    private void accept() {
        receipts.confirmed(link, window.windowId, transaction, true);
        assertEquals(CONFIRMED, receipts.poll(link, window, window.windowId));
        receipts.reset();
    }

    private void checkCredit(int amount) {
        assertEquals(amount, action.takeReceivedTarget());
        assertEquals(amount == 0 ? Map.of() : Map.of(target, amount), action.takeRecoveredOutputs());
        assertEquals(0, action.takeReceivedTarget());
        assertTrue(action.takeRecoveredOutputs().isEmpty());
    }

    private void collect(int amount) {
        int before = action.getItemsExtracted();
        shift(1, amount);
        accept();
        for (int i = 0; i < 10 && action.getItemsExtracted() == before; i++) running();
        assertEquals(before + amount, action.getItemsExtracted());
        checkCredit(amount);
    }

    @Test void cancelledRunSuppliesInputsAndIntermediatesWithoutClaimingNewOutput() {
        player.openContainer = null;
        action = MachineRecoveryHarvestAction.findMaterials(pos, target, 20, Map.of());
        running();
        open(61);
        gt.when(() -> GtMachineInspector.isMachineActive(tile)).thenReturn(true);
        machine.setInventorySlotContents(0, cells(14));
        shift(1, 7);
        accept();
        running();
        checkCredit(0);
        assertEquals(1, transaction);
        assertEquals(14, machine.getStackInSlot(0).stackSize);
        // 加工期间又消耗了一只，停机后只取剩下的 13 只。
        gt.when(() -> GtMachineInspector.isMachineActive(tile)).thenReturn(false);
        shift(0, 13);
        accept();
        running();
        assertEquals(20, action.getItemsExtracted());
        assertEquals(2, transaction);
        checkCredit(0);
        verify(StationRegistry.get()).rememberMove(pos, target, -13, true);
    }

    @Test void replenishedOutputStopsAtConfirmedDemandEvenWhileRunning() {
        player.openContainer = null;
        action = MachineRecoveryHarvestAction.findMaterials(pos, target, 5, Map.of());
        running();
        open(61);
        gt.when(() -> GtMachineInspector.isMachineActive(tile)).thenReturn(true);
        shift(1, 2);
        accept();
        machine.setInventorySlotContents(1, cells(4));
        for (int i = 0; i < 12 && transaction < 2; i++) running();
        assertEquals(2, transaction);
        assertEquals(2, action.getItemsExtracted());
        accept();
        machine.setInventorySlotContents(1, cells(64));
        var status = RUNNING;
        for (int i = 0; status == RUNNING && i < 15; i++) status = action.tick(mc);
        assertEquals(DONE, status, action::getFailureReason);
        assertEquals(6, action.getItemsExtracted());
        assertEquals(64, machine.getStackInSlot(1).stackSize);
        assertEquals(2, transaction);
        checkCredit(0);
    }

    @Test void oneRequestedItemAllowsOneWholeStackWithoutReopeningOrTakingTheInput() {
        player.openContainer = null;
        action = MachineRecoveryHarvestAction.findMaterials(pos, target, 1, Map.of());
        running();
        open(61);
        machine.setInventorySlotContents(0, cells(12));
        shift(1, 64);
        accept();
        player.openContainer = null;
        running();
        assertEquals(DONE, action.tick(mc));
        assertEquals(64, action.getItemsExtracted());
        assertEquals(12, machine.getStackInSlot(0).stackSize);
        assertEquals(2, walks.constructed().size());
        assertEquals(1, transaction);
        checkCredit(0);
    }

    @Test void registeredMachineOutsideTheLoadedChunkIsVisitedBeforeDeclaringItMissing() {
        player.openContainer = null;
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(null);
        action = new MachineRecoveryHarvestAction(List.of(pos), target);
        running();
        assertEquals(2, walks.constructed().size());
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        open(60);
        collect(9);
        assertEquals(1, transaction);
    }

    @Test void lastCellIsCreditedOnceWhenWindowClosesAfterPollAndReset() {
        for (int amount : new int[] {17, 1, 1, 1, 1}) collect(amount);
        assertEquals(21, action.getItemsExtracted());
        player.openContainer = null;
        running();
        open(59);
        collect(5);
        assertEquals(26, action.getItemsExtracted());
        shift(1, 1);
        accept();
        assertNull(bag.getItemStack());
        assertEquals(27, MachineTransfer.carried(bag, cells(1)));
        // 关屏动画跳过了成功 poll 后的回收帧。
        player.openContainer = null;
        running();
        assertEquals(27, action.getItemsExtracted());
        checkCredit(1);
        open(61);
        var status = RUNNING;
        for (int i = 0; i < 30 && status == RUNNING; i++) status = action.tick(mc);
        assertEquals(DONE, status, action::getFailureReason);
        assertEquals(27, action.getItemsExtracted());
        checkCredit(0);
        assertEquals(7, transaction);
        assertEquals(3, walks.constructed().size());
    }

    @Test void sameTickWindowLossStillConsumesTheAcceptedBatchOnlyOnce() {
        shift(1, 2);
        receipts.confirmed(link, 57, transaction, true);
        player.openContainer = null;
        assertEquals(UNKNOWN, receipts.poll(link, null, -1));
        boolean accepted = receipts.allAcceptedOnSameConnection(link);
        assertTrue(action.tryReconcileWindowLoss(mc, accepted));
        assertFalse(action.tryReconcileWindowLoss(mc, accepted));
        receipts.reset();
        open(59);
        checkCredit(2);
        assertEquals(2, action.getItemsExtracted());
        assertEquals(1, transaction);
    }

    @Test void deferredShiftUsesTheInventoryAndReceiptAtDispatch() {
        // 强制这次 Shift 等一帧。排队期间进包的旧货不属于这次回收。
        try (var pickup = mockStatic(OutputPickup.class)) {
            pickup.when(() -> OutputPickup.shiftPrivate(any(), same(window), same(window.getSlot(1))))
                    .thenAnswer(call -> {
                        call.getArgument(0, GuiClickDriver.class).setCooldown(1);
                        return call.callRealMethod();
                    });
            machine.setInventorySlotContents(1, cells(3));
            for (int i = 0; i < 5; i++) running();
            assertEquals(0, transaction);
            bag.setInventorySlotContents(8, cells(10));
            running();
        }
        assertEquals(1, transaction);
        accept();
        player.openContainer = null;
        running();
        assertEquals(13, MachineTransfer.carried(bag, cells(1)));
        checkCredit(3);
    }

    @Test void returnedInputsAreNotNewOutputEvenIfTheyMatchTheTarget() {
        shift(0, 4);
        accept();
        player.openContainer = null;
        running();
        assertEquals(4, action.getItemsExtracted());
        checkCredit(0);
    }

    @Test void extraProductionInTheSameShiftCountsOnlyTheActualGain() {
        bag.setInventorySlotContents(8, cells(10));
        shift(1, 3);
        accept();
        bag.setInventorySlotContents(8, cells(14));
        player.openContainer = null;
        running();
        assertEquals(4, action.getItemsExtracted());
        checkCredit(4);
    }

    @Test void openWindowStillCreditsAPartialOutputByActualGain() {
        shift(1, 4);
        accept();
        bag.setInventorySlotContents(8, cells(3));
        for (int i = 0; i < 10 && action.getItemsExtracted() == 0; i++) running();
        checkCredit(3);
        assertEquals(3, action.getItemsExtracted());
        assertEquals(1, transaction);
    }

    @Test void confirmationSurvivesAnOpenFrameWaitingForTheInventory() {
        shift(1, 4);
        accept();
        bag.setInventorySlotContents(8, null);
        running();
        checkCredit(0);
        bag.setInventorySlotContents(8, cells(4));
        player.openContainer = null;
        running();
        checkCredit(4);
        assertEquals(1, transaction);
    }

    @ParameterizedTest @ValueSource(strings = {"unconfirmed", "late", "resynced", "timeout"})
    void secondShiftCannotUseTheFirstAcceptanceOrARejectedResync(String scenario) {
        collect(2);
        shift(1, 4);
        if (scenario.equals("resynced")) {
            receipts.confirmed(link, 57, transaction, false);
            receipts.windowApplied(link, window, 57);
            receipts.cursorApplied(link, window);
            assertEquals(RESYNCED, receipts.poll(link, window, 57));
        } else {
            receipts.confirmed(link, 57, (short) (transaction - 1), true);
            assertEquals(PENDING, receipts.poll(link, window, 57));
            if (scenario.equals("timeout")) {
                for (int i = 1; i < ClickReceipts.TIMEOUT; i++) receipts.poll(link, window, 57);
                assertEquals(UNKNOWN, receipts.poll(link, window, 57));
            }
        }
        receipts.reset();
        if (scenario.equals("late")) receipts.confirmed(link, 57, transaction, true);
        player.openContainer = null;
        assertEquals(FAILED, action.tick(mc));
        assertEquals(2, action.getItemsExtracted());
        checkCredit(0);
        assertEquals(2, transaction);
        assertEquals(1, walks.constructed().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"partial", "zero", "oversize", "meta", "nbt", "cursor", "link", "tile", "window"})
    void acceptanceAloneCannotProveAnIntactTransfer(String scenario) {
        bag.setInventorySlotContents(8, cells(10));
        shift(1, 4);
        accept();
        assertEquals(14, bag.mainInventory[8].stackSize);
        player.openContainer = null;
        switch (scenario) {
            case "partial" -> bag.setInventorySlotContents(8, cells(13));
            case "zero" -> bag.setInventorySlotContents(8, cells(10));
            case "oversize" -> bag.setInventorySlotContents(7, cells(61));
            case "meta" -> bag.setInventorySlotContents(8, new ItemStack(cell, 14, 30651));
            case "nbt" -> bag.mainInventory[8].setTagCompound(new NBTTagCompound());
            case "cursor" -> bag.setItemStack(cells(1));
            case "link" -> when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
            case "tile" -> when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(mock(TileEntity.class));
            case "window" -> {
                player.openContainer = new ContainerChest(bag, machine);
                player.openContainer.windowId = 57;
            }
        }
        assertEquals(FAILED, action.tick(mc));
        assertEquals(0, action.getItemsExtracted());
        checkCredit(0);
        assertEquals(1, transaction);
        assertEquals(1, walks.constructed().size());
    }

    @Test void cancellationRetiresThePickupWithoutPullingThePlayerBack() {
        shift(1, 1);
        accept();
        player.openContainer = null;
        action.cancel(mc);
        assertEquals(DONE, action.tick(mc));
        checkCredit(0);
        assertEquals(1, walks.constructed().size());
    }

    private void exhaustReinspections() {
        for (int number : new int[] {58, 59}) {
            player.openContainer = null;
            running();
            open(number);
        }
    }

    @Test void consecutiveLossesWithoutAPickupStopAfterTwoReopens() {
        exhaustReinspections();
        player.openContainer = null;
        assertEquals(FAILED, action.tick(mc));
        assertEquals(3, walks.constructed().size());
        assertEquals(0, transaction);
        checkCredit(0);
    }

    @Test void exhaustedReopensCannotDiscardAnAlreadyVerifiedStack() {
        // 先用完两次没有在途点击的复查，再连续丢失有确认的窗口。
        exhaustReinspections();
        for (int n = 1; n <= 4; n++) {
            shift(1, 1);
            accept();
            player.openContainer = null;
            running();
            assertEquals(n, action.getItemsExtracted());
            checkCredit(1);
            if (n < 4) open(59 + n);
        }
        assertEquals(FAILED, action.tick(mc));
        checkCredit(0);
        assertEquals(4, action.getItemsExtracted());
        assertEquals(4, transaction);
        assertEquals(6, walks.constructed().size());
    }
}
