package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionJob;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.world.HazardPolicy;
import com.gtnhrts.production.execution.RecordedTransfer;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityChest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.DirectFluidInputTest.fluid;
import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 单击走原版箱子和背包，单独控制服务端回执、窗口丢失和重新同步的时机。 */
class PausedStorageWithdrawalTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic chest = new InventoryBasic("coal", false, 54);
    private final TileEntityChest host = new TileEntityChest();
    private final BlockPos3 pos = new BlockPos3(1, 64, 2);
    private final ItemStack coal = new ItemStack(new Item(), 48);
    private final ItemKey key = ItemKeyAdapter.fromStack(coal);
    private final ClickReceipts receipts = ClickReceipts.live();
    private net.minecraft.inventory.Container window;
    private StorageFetchAction fetch;
    private MockedStatic<Loader> loader;
    private MockedStatic<StationRegistry> registry;
    private short sent, confirmed;

    @BeforeEach void start() {
        loader = mockStatic(Loader.class);
        // 无头环境没有 Forge 流体注册表，也不应把模拟库存写入实际仓储缓存。
        registry = mockStatic(StationRegistry.class);
        var stations = mock(StationRegistry.class);
        registry.when(StationRegistry::get).thenReturn(stations);
        receipts.reset();
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(host);
        mc.thePlayer = player;
        player.inventory = bag;
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int id = call.getArgument(0), slot = call.getArgument(1);
            int button = call.getArgument(2), mode = call.getArgument(3);
            assertSame(window, player.openContainer);
            assertEquals(window.windowId, id);
            var result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, id, slot, button, mode, ++sent);
            return result;
        });
        chest.setInventorySlotContents(19, coal.copy());
        // 故障快照里同箱还有三组煤，不能用“非空箱”代替本次窗口收到 S30 的证据。
        chest.setInventorySlotContents(20, new ItemStack(coal.getItem(), 64));
        chest.setInventorySlotContents(21, new ItemStack(coal.getItem(), 64));
        chest.setInventorySlotContents(22, new ItemStack(coal.getItem(), 19));
        ClickReceipts.enterDispatch();
    }

    @AfterEach void stop() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
        registry.close();
        loader.close();
    }

    private void open(int id) {
        player.openContainer = window = new ContainerChest(bag, chest);
        window.windowId = id;
        fetch.bindFetchWindow(window);
    }

    // 铁箱和储罐窗口都不继承 ContainerChest。
    private Container slotWindow(InventoryBasic storage, boolean iron) {
        return new Container() {
            {
                for (int i = 0; i < storage.getSizeInventory(); i++)
                    addSlotToContainer(iron ? new cpw.mods.ironchest.ValidatingSlot(storage, i) : new Slot(storage, i, 0, 0));
                for (int i = 0; i < 36; i++) addSlotToContainer(new Slot(bag, (i + 9) % 36, 0, 0));
            }
            @Override public boolean canInteractWith(EntityPlayer user) { return true; }
        };
    }

    private void openSlots(int id, InventoryBasic storage, boolean iron) {
        player.openContainer = window = slotWindow(storage, iron);
        window.windowId = id;
        fetch.bindFetchWindow(window);
        ChestWindowSync.applied(window, id, window.inventorySlots.size());
    }

    private void pickup(int need) {
        // Two consecutive slow batches put this connection in single-click mode so the
        // interruption has a reproducible point inside the split.
        Object previous = new Object();
        for (short id = 1; id <= 2; id++) {
            receipts.beginOverlay(link, previous, 87);
            receipts.sent(link, 87, 19, 0, 0, id);
            assertTrue(receipts.endOverlay());
            for (int i = 0; i < 8; i++) assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, previous, 87));
            receipts.confirmed(link, 87, id, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, previous, 87));
            receipts.reset();
        }
        fetch = new StorageFetchAction(pos, Map.of(key, need));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(1, sent);
        assertEquals(48, bag.getItemStack().stackSize);
        assertNull(chest.getStackInSlot(19));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void fullWindowIsRepublishedAfterRebuildDuringWithdrawal(boolean barrel) {
        registry.close();
        var stations = spy(StationRegistry.get());
        registry = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
        registry.when(StationRegistry::get).thenReturn(stations);
        doNothing().when(stations).ensureDiskCacheLoaded(mc);
        var first = replaceTile(barrel);
        window = barrel ? new ganymedes01.etfuturum.inventory.ContainerChestGeneric(bag,
                (ganymedes01.etfuturum.tileentities.TileEntityBarrel) first)
                : new binnie.core.craftgui.minecraft.ContainerCraftGUI(bag,
                (binnie.core.machines.TileEntityMachine) first);
        window.windowId = 89;
        player.openContainer = window;
        int size = barrel ? 27 : 400;
        window.getSlot(0).putStack(coal.copy());
        var steel = new ItemStack(new Item(), 37, 42);
        window.getSlot(size - 1).putStack(steel);
        var ingot = ItemKeyAdapter.fromStack(steel);
        assertFalse(key.matches(ingot));
        fetch = new StorageFetchAction(pos, Map.of(key, 1));
        fetch.bindFetchWindow(window);
        try (var game = mockStatic(Minecraft.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            ChestWindowSync.applied(window, 89, size);
            assertFalse(stations.recordInspectedInventory(pos, window));
            ChestWindowSync.applied(window, 89, size + 36);
            assertTrue(stations.recordInspectedInventory(pos, window));
            assertEquals(37, stations.getStoredCountIn(pos, ingot));
            for (int i = 0; sent == 0 && i < 10; i++) assertEquals(RUNNING, fetch.tick(mc));
            assertTrue(sent > 0);
            assertEquals(0, stations.getStoredCountIn(pos, key), "An in-flight stack is not available twice");
            assertEquals(37, stations.getStoredCountIn(pos, ingot));
            assertTrue(stations.needsStorageInspection(pos));
            first.invalidate();
            if (barrel) when(mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z)).thenReturn(8);
            replaceTile(barrel);
            replaceTile(barrel);
            var other = new ContainerChest(bag, chest);
            other.windowId = 90;
            ChestWindowSync.applied(other, 90, other.inventorySlots.size());
            complete();
            assertEquals(1, fetch.getTotalFetchedCount());
            assertEquals(47, stations.getStoredCountIn(pos, key));
            assertEquals(37, stations.getStoredCountIn(pos, ingot));
            assertEquals(size - 2, stations.getKnownFreeSlots(pos));
        } finally {
            stations.clear();
        }
    }

    private net.minecraft.tileentity.TileEntity replaceTile(boolean barrel) {
        net.minecraft.tileentity.TileEntity current = barrel
                ? new ganymedes01.etfuturum.tileentities.TileEntityBarrel()
                : new binnie.core.machines.TileEntityMachine();
        current.setWorldObj(mc.theWorld);
        current.xCoord = pos.x;
        current.yCoord = pos.y;
        current.zCoord = pos.z;
        when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(current);
        return current;
    }

    @Test void twoStacksDispatchOnConsecutiveReceiptsAndQuarantineEachWithdrawal() {
        chest.setInventorySlotContents(20, new ItemStack(coal.getItem(), 16));
        chest.setInventorySlotContents(21, null);
        chest.setInventorySlotContents(22, null);
        fetch = new StorageFetchAction(pos, Map.of(key, 64));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(1, sent);
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(1, sent);
        acknowledge();
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(2, sent);
        assertEquals(48, fetch.getTotalFetchedCount());
        acknowledge();
        assertEquals(DONE, fetch.tick(mc));
        assertEquals(64, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
        verify(StationRegistry.get(), never()).invalidateStorageSnapshot(pos);
        verify(StationRegistry.get(), times(2)).pendingStorageMove(eq(pos), any());
        verify(StationRegistry.get()).rememberMove(pos, key, -48, false);
        verify(StationRegistry.get()).rememberMove(pos, key, -16, false);
        verify(StationRegistry.get(), times(2)).recordOpenStorageContainer(pos, window);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"chest", "me", "hot"})
    void ordinaryWireNeedsNoArmorAndMeReportsActualThermalWarning(String source) {
        var sample = chest.getStackInSlot(19);
        var wire = new ItemKey(key.registryId, key.meta, "1x退火铜导线", java.util.Set.of("wireGt01AnnealedCopper"));
        fetch = new StorageFetchAction(pos, Map.of(wire, 48));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var safety = mockStatic(HotItemSafetyHelper.class)) {
            adapter.when(() -> ItemKeyAdapter.fromStack(sample)).thenReturn(wire);
            safety.when(() -> HotItemSafetyHelper.navigationProtection(player)).thenReturn(HazardPolicy.UNPROTECTED);
            if (source.equals("chest")) {
                complete();
                assertNull(chest.getStackInSlot(19));
            } else try (var bridge = mockStatic(UnifiedStorageBridge.class)) {
                if (source.equals("hot")) {
                    safety.when(() -> HotItemSafetyHelper.unsafeCarrier(player, sample)).thenReturn(true);
                    safety.when(() -> HotItemSafetyHelper.carrierWarning(sample)).thenReturn("heat protection");
                }
                bridge.when(() -> UnifiedStorageBridge.isAe2MonitorableContainer(window)).thenReturn(true);
                bridge.when(() -> UnifiedStorageBridge.openedTerminal(mc, window, null)).thenReturn(pos);
                bridge.when(() -> UnifiedStorageBridge.readAe2Snapshot(mc, window)).thenAnswer(c ->
                        bag.mainInventory[11] == null ? new UnifiedStorageBridge.Ae2Snapshot(
                                UnifiedStorageBridge.Ae2Status.AVAILABLE, List.of(new UnifiedStorageBridge.StoredEntry(sample, 48)), 1)
                                : new UnifiedStorageBridge.Ae2Snapshot(UnifiedStorageBridge.Ae2Status.EMPTY, List.of(), 2));
                bridge.when(() -> UnifiedStorageBridge.requestAe2Items(same(mc), same(window), eq(wire), anyBoolean(),
                        eq(48), any(), anyInt(), anyBoolean(), anyBoolean())).thenAnswer(c -> {
                    if (!c.<java.util.function.Predicate<ItemStack>>getArgument(5).test(sample)) return null;
                    bag.setInventorySlotContents(11, sample.copy());
                    return new UnifiedStorageBridge.Ae2Transfer(sample, 1, 48, false);
                });
                var status = RUNNING;
                for (int tick = 0; tick < 300 && status == RUNNING; tick++) status = fetch.tick(mc);
                if (source.equals("hot")) {
                    assertTrue(fetch.getFailureReason().contains("heat protection"), fetch::getFailureReason);
                    assertTrue(fetch.getFailureReason().contains(wire.displayName), fetch::getFailureReason);
                    assertEquals(0, fetch.getTotalFetchedCount());
                    return;
                }
                assertEquals(DONE, status, fetch::getFailureReason);
            }
            assertEquals(48, fetch.getTotalFetchedCount(), fetch::diagnosticDetail);
            assertNull(bag.getItemStack());
        }
    }

    @Test void lastStackInAnAlreadySyncedChestNeedsNoSecondEmptyWindowWait() {
        for (int i = 20; i <= 22; i++) chest.setInventorySlotContents(i, null);
        fetch = new StorageFetchAction(pos, Map.of(key, 48));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        assertEquals(RUNNING, fetch.tick(mc));
        acknowledge();
        assertEquals(DONE, fetch.tick(mc));
        assertEquals(48, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void readOnlyStockReportsTheActualChestAndDoesNotSendClicks() {
        fetch = new StorageFetchAction(pos, Map.of(key, 48));
        open(89);
        for (int i = 19; i <= 22; i++) {
            var slot = spy(window.getSlot(i));
            doReturn(false).when(slot).canTakeStack(player);
            window.inventorySlots.set(i, slot);
        }
        ChestWindowSync.applied(window, 89, 90);
        complete();
        assertEquals(0, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
        var reason = fetch.skipReason();
        assertTrue(reason.contains("只读") || reason.contains("Read-only"), reason);
        assertTrue(reason.contains(pos.toString()));
        assertTrue(fetch.diagnosticDetail().contains(reason));
    }

    @Test void fastOrdinarySplitWaitsForBothRepliesAndCreditsOnlyTheHalfStack() {
        fetch = new StorageFetchAction(pos, Map.of(key, 24));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(2, sent);
        assertEquals(24, chest.getStackInSlot(19).stackSize);
        assertEquals(24, bag.mainInventory[9].stackSize);
        assertNull(bag.getItemStack());
        receipts.confirmed(link, 89, ++confirmed, true);
        assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, window, 89));
        assertEquals(0, fetch.getTotalFetchedCount());
        complete();
        assertEquals(24, fetch.getTotalFetchedCount());
        assertEquals(2, sent);
    }

    private void acknowledge() {
        if (sent == confirmed) return;
        while (confirmed < sent) receipts.confirmed(link, window.windowId, ++confirmed, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, window.windowId));
        receipts.reset();
    }

    private void reopen(int keep) {
        acknowledge();
        for (int i = 0; i < keep && keep < 48; i++) window.slotClick(65, 1, 0, player);
        window.slotClick(keep == 48 ? 65 : 19, 0, 0, player);
        assertNull(bag.getItemStack());
        player.openContainer = null;
        assertEquals(RUNNING, fetch.tick(mc));
        open(91);
    }

    private void complete() {
        for (int i = 0; i < 100; i++) {
            acknowledge();
            var state = fetch.tick(mc);
            if (state == DONE) return;
            assertEquals(RUNNING, state, fetch.getFailureReason());
        }
        fail(fetch.diagnosticDetail());
    }

    private void returnHeldItems() {
        for (int tick = 0; tick < 30 && fetch.hasPendingTransfer(); tick++) {
            acknowledge();
            assertEquals(RUNNING, fetch.tick(mc));
        }
        assertNull(bag.getItemStack());
    }

    private void finishReturn(CursorReturn recovery) {
        assertNotNull(recovery);
        for (int t = 0; t < 70; t++) {
            acknowledge();
            if (recovery.tick(mc)) return;
        }
        fail("Return did not finish");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "false,false,0", "false,false,1", "false,true,0", "false,true,1",
            "true,false,0", "true,false,1", "true,true,0", "true,true,1"
    })
    void reboundReplansOnlyUnreceivedCells(boolean iron, boolean filled, int kept) {
        var cell = new DirectFluidInputTest.Cell();
        var stack = new ItemStack(cell, 39);
        stack.setTagCompound(new NBTTagCompound());
        int units = filled ? 144 : 1;
        if (filled) cell.fill(stack, fluid(units), true);
        var storage = iron ? new InventoryBasic("obsidian", false, 108) : chest;
        storage.setInventorySlotContents(19, stack);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("IC2:itemFluidCell");
            var request = filled ? ItemKey.fluid("water") : ItemKeyAdapter.fromStack(stack);
            fetch = new StorageFetchAction(pos, Map.of(request, 3 * units));
            if (!filled) fetch.forCellReturn(ItemKeyAdapter::isEmptyFluidContainer);
            if (iron) openSlots(19, storage, true);
            else {
                open(19);
                ChestWindowSync.applied(window, 19, 90);
            }
            for (int i = 0; i < 25 && sent < 2 + kept; i++) {
                acknowledge();
                assertEquals(RUNNING, fetch.tick(mc));
            }
            acknowledge();
            assertEquals(38 - kept, bag.getItemStack().stackSize);
            bag.getItemStack().stackSize++; // 先到光标回包，目标格稍后才撤回最后一次右键。
            for (int i = 0; i < 10; i++) assertEquals(RUNNING, fetch.tick(mc));
            assertEquals(2 + kept, sent);
            assertEquals(kept + 1, bag.mainInventory[9].stackSize);
            if (--bag.mainInventory[9].stackSize == 0) bag.mainInventory[9] = null;
            returnHeldItems();
            assertEquals(kept, fetch.getTotalFetchedCount());
            assertEquals((3 - kept) * units, fetch.remainingUnits(request));
            complete();
            assertEquals(36, storage.getStackInSlot(19).stackSize);
            assertNull(bag.getItemStack());
            assertEquals(3, fetch.getTotalFetchedCount());
            assertEquals(3 * units, StorageFetchAction.countInPlayerMainInv(mc, request));
            if (filled) assertEquals(Map.of("water", 432), fetch.sessionResult().fluidsDrainedMb());
            else assertEquals(3, fetch.sessionResult().itemsTakenFromTarget().values().iterator().next());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"split", "ready", "held", "sent", "drift"})
    void tankWindowLossDependsOnFluidClickAndCursor(String interruption) {
        var water = ItemKey.fluid("water");
        var cell = new DirectFluidInputTest.Cell();
        bag.mainInventory[9] = new ItemStack(cell, 64);
        bag.mainInventory[9].setTagCompound(new NBTTagCompound());
        var backing = new net.minecraftforge.fluids.FluidTank(64000);
        backing.setFluid(fluid(40000));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        fetch = new StorageFetchAction(pos, Map.of(water, 23000));
        var ports = new InventoryBasic("tank", false, 2);
        openSlots(53, ports, false);
        var walk = mock(WalkAndOpenAction.class);
        when(walk.tick(mc)).thenAnswer(call -> {
            player.openContainer = window = slotWindow(ports, false);
            window.windowId = 54;
            ChestWindowSync.applied(window, 54, 38);
            return DONE;
        });
        when(StationRegistry.get().findHolderSide(eq(pos), anyMap(), anySet())).thenReturn(-1);
        try (var bridge = mockStatic(UnifiedStorageBridge.class, CALLS_REAL_METHODS);
             var storage = mockStatic(GtStorageTank.class, CALLS_REAL_METHODS);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var opener = mockStatic(WalkAndOpenAction.class)) {
            opener.when(() -> WalkAndOpenAction.storage(eq(pos), anyString(), isNull())).thenReturn(walk);
            bridge.when(() -> UnifiedStorageBridge.isGtDigitalTank(host)).thenReturn(true);
            storage.when(() -> GtStorageTank.matchesWindow(any(), same(host))).thenReturn(true);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(any())).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, true)).thenAnswer(call -> {
                var held = bag.getItemStack();
                assertEquals(23, held.stackSize);
                assertEquals(1000, cell.fill(held, tank.getValue(), true));
                backing.setFluid(fluid(17000));
                tank.setValue(backing.getFluid(), false, false);
                return true;
            });
            int pause = switch (interruption) {
                case "held", "drift" -> 1;
                case "split" -> 2;
                default -> 7;
            };
            for (int tick = 0; tick < 70 && sent < pause; tick++) {
                assertEquals(RUNNING, fetch.tick(mc), fetch.diagnosticDetail());
                acknowledge();
            }
            assertEquals(pause, sent);
            assertEquals(40000, tank.getValue().amount);
            if (interruption.equals("drift")) {
                assertEquals(32, bag.getItemStack().stackSize);
                bag.getItemStack().stackSize--;
                bag.mainInventory[9].stackSize++;
            } else {
                if (interruption.equals("sent")) {
                    for (int tick = 0; tick < 15 && tank.getValue().amount == 40000; tick++) {
                        assertEquals(RUNNING, fetch.tick(mc));
                        acknowledge();
                    }
                    assertEquals(17000, tank.getValue().amount);
                    window.slotClick(3, 0, 0, player);
                }
                player.openContainer = player.inventoryContainer;
                if (interruption.equals("held") || interruption.equals("sent")) {
                    assertEquals(interruption.equals("sent"), bag.getItemStack() == null);
                    if (interruption.equals("sent")) {
                        // A filled cell alone cannot settle the sent transfer. Wait for the bounded sync window.
                        for (int wait = 1; wait < 60; wait++) {
                            var status = fetch.tick(mc);
                            if (status == IExecutionStep.Status.DONE) {
                                assertEquals(23, fetch.getTotalFetchedCount());
                                assertEquals(23000, StorageFetchAction.countInPlayerMainInv(mc, water));
                                gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, true), times(1));
                                verify(walk, never()).tick(mc);
                                return;
                            }
                            assertEquals(RUNNING, status);
                            assertEquals(0, fetch.getTotalFetchedCount());
                        }
                    }
                    var hold = assertThrows(ClickReceipts.Hold.class, () -> fetch.tick(mc));
                    assertTrue(hold.getMessage().contains("储罐操作中窗口改变"));
                    verify(walk, never()).tick(mc);
                    assertEquals(0, fetch.getTotalFetchedCount());
                    return;
                }
                assertNull(bag.getItemStack());
                assertEquals(RUNNING, fetch.tick(mc));
                assertFalse(fetch.hasPendingTransfer());
                assertEquals(23000, fetch.remainingUnits(water));
            }
            complete();
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, true), times(1));
            verify(walk, times(interruption.equals("drift") ? 0 : 1)).tick(mc);
            if (interruption.equals("ready")) assertEquals(9, sent, "重开后只需拿起和放下");
            assertEquals(23, fetch.getTotalFetchedCount());
            assertEquals(Map.of("water", 23000), fetch.sessionResult().fluidsDrainedMb());
            assertEquals(23000, StorageFetchAction.countInPlayerMainInv(mc, water));
            assertEquals(17000, tank.getValue().amount);
            assertEquals(64, java.util.Arrays.stream(bag.mainInventory).filter(java.util.Objects::nonNull)
                    .mapToInt(s -> s.stackSize).sum());
            assertNull(bag.getItemStack());
        }
    }

    @Test void onlyASyncedSearchWithNoPhysicalMatchReportsAnEmptySource() {
        for (int slot = 19; slot <= 22; slot++) chest.setInventorySlotContents(slot, null);
        fetch = new StorageFetchAction(pos, Map.of(key, 1));
        open(89);
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
        ChestWindowSync.applied(window, 89, 90);
        complete();
        assertEquals(java.util.Set.of(key), fetch.getStorageExhaustedKeys());
        assertEquals(StorageFetchAction.VisitOutcome.EMPTY, fetch.visitOutcome());
        assertEquals(0, sent);
    }

    @Test void refusedFirstPickupDropsQueuedPlacementsAndFetchesOnlyTheMissingOne() {
        pickup(1);
        receipts.confirmed(link, 89, ++confirmed, false);
        window.slotClick(19, 0, 0, player);
        assertNull(bag.getItemStack());
        receipts.windowApplied(link, window, 89);
        assertFalse(fetch.reconcileRejected(mc));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 89));
        assertTrue(fetch.reconcileRejected(mc));
        assertEquals(0, fetch.getTotalFetchedCount());
        receipts.reset();
        complete();
        assertEquals(1, fetch.getTotalFetchedCount());
        assertEquals(1, bag.mainInventory[9].stackSize);
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void serverCorrectedFirstPlacementReturnsOnly47WithoutRepeatingTheWithdrawal() {
        pickup(1);
        acknowledge();
        bag.mainInventory[9] = new ItemStack(coal.getItem());
        for (int t = 0; t < 15 && sent == 1; t++) fetch.tick(mc);
        assertEquals(2, sent);
        assertEquals(2, bag.mainInventory[9].stackSize);
        receipts.confirmed(link, 89, ++confirmed, false);
        bag.mainInventory[9].stackSize = 1;
        receipts.windowApplied(link, window, 89);
        assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, window, 89));
        assertFalse(receipts.canReturnCursor(link, window, 89));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 89));
        assertTrue(receipts.canReturnCursor(link, window, 89));
        var recovery = fetch.recoverCursor(mc);
        receipts.reset();
        finishReturn(recovery);
        complete();
        assertEquals(3, sent);
        assertEquals(1, fetch.getTotalFetchedCount());
        assertEquals(1, bag.mainInventory[9].stackSize);
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void persistentDestinationDriftStopsAfterThreeRetriesWithAnEmptyCursor() {
        pickup(3);
        int changes = 0;
        boolean holding = false;
        for (int tick = 0; tick < 100; tick++) {
            if (sent > confirmed) {
                for (int n = 0; n < 8; n++)
                    assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, window, 89));
            }
            acknowledge();
            if (bag.getItemStack() != null && !holding) {
                bag.mainInventory[9 + changes++] = new ItemStack(new Item(), 1, 7);
            }
            holding = bag.getItemStack() != null;
            try {
                fetch.tick(mc);
            } catch (ClickReceipts.Hold exhausted) {
                assertEquals(4, changes);
                assertEquals(48, chest.getStackInSlot(19).stackSize);
                assertNull(bag.getItemStack());
                assertEquals(0, fetch.getTotalFetchedCount());
                return;
            }
        }
        fail("changes=" + changes + " " + fetch.diagnosticDetail());
    }

    @Test void anotherItemTakingTheEmptySlotDoesNotLoseTheWithdrawal() {
        pickup(3);
        acknowledge();
        ItemStack other = new ItemStack(new Item(), 1, 7);
        bag.mainInventory[9] = other;
        returnHeldItems();
        complete();
        assertSame(other, bag.mainInventory[9]);
        assertEquals(45, chest.getStackInSlot(19).stackSize);
        assertEquals(3, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void occupiedSourceAndDestinationReplanWithinTheSameChest() {
        pickup(3);
        acknowledge();
        var other = new ItemStack(new Item(), 1, 7);
        chest.setInventorySlotContents(19, other);
        bag.mainInventory[9] = other.copy();
        returnHeldItems();
        complete();
        assertSame(other, chest.getStackInSlot(19));
        assertEquals(45, chest.getStackInSlot(0).stackSize);
        assertEquals(3, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void fullInventoryReturnsTheWholeStackWithoutCreditingTheOrder() {
        pickup(1);
        acknowledge();
        for (int i = 0; i < 36; i++) bag.mainInventory[i] = new ItemStack(new Item(), 64, 7);
        returnHeldItems();
        assertFalse(fetch.hasPendingTransfer());
        assertEquals(0, fetch.getTotalFetchedCount());
        assertEquals(1, fetch.remainingUnits(key));
        assertEquals(48, chest.getStackInSlot(19).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void pickingUpTheLastCoalWhileSplittingDoesNotCountAsAChestWithdrawal() {
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 63);
        pickup(1);
        acknowledge();
        // The magnet filled the very slot picked for the split before the placement click.
        bag.mainInventory[9].stackSize++;
        complete();
        assertEquals(2, sent, "one pickup, one return to the same slot");
        assertEquals(48, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertNull(bag.mainInventory[10]);
        assertNull(bag.getItemStack());
        assertFalse(fetch.hasPendingTransfer());
        assertEquals(0, fetch.getTotalFetchedCount());
        assertFalse(fetch.sessionResult().hasAnyPhysicalTransfer());
        assertEquals(0, fetch.remainingUnits(key));
    }

    @Test void pickupDuringASplitOnlyLeavesTheUnfilledDemandForTheNextSlot() {
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 63);
        pickup(3);
        acknowledge();
        bag.mainInventory[9].stackSize++;
        complete();
        assertEquals(46, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertEquals(2, bag.mainInventory[10].stackSize);
        assertEquals(2, fetch.getTotalFetchedCount());
        assertEquals(0, fetch.remainingUnits(key));
        assertNull(bag.getItemStack());
    }

    @Test void pickupLeavingOnlyPartOfTheSpaceForALargeSplitReplansTheShortfall() {
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 17);
        pickup(47);
        acknowledge();
        bag.mainInventory[9].stackSize++;
        complete();
        assertEquals(2, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertNull(bag.mainInventory[10]);
        assertEquals(46, fetch.getTotalFetchedCount());
        assertEquals(0, fetch.remainingUnits(key));
        assertNull(bag.getItemStack());
    }

    @Test void pickupAndOneSuccessfulPlacementTogetherFillTheTarget() {
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 62);
        pickup(2);
        acknowledge();
        bag.mainInventory[9].stackSize++;
        complete();
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertNull(bag.mainInventory[10]);
        assertEquals(1, fetch.getTotalFetchedCount());
        assertEquals(0, fetch.remainingUnits(key));
        assertNull(bag.getItemStack());
    }

    @Test void pickingUpTwoItemsCanFillTheLastSpaceAndStartAnotherStack() {
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 63);
        pickup(1);
        acknowledge();
        bag.mainInventory[9].stackSize++;
        bag.mainInventory[10] = new ItemStack(coal.getItem());
        complete();
        assertEquals(2, sent);
        assertEquals(48, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertEquals(1, bag.mainInventory[10].stackSize);
        assertEquals(0, fetch.getTotalFetchedCount());
        assertFalse(fetch.sessionResult().hasAnyPhysicalTransfer());
        assertEquals(0, fetch.remainingUnits(key));
        assertNull(bag.getItemStack());
    }

    @Test void aWholeNewStackCanOccupyTheEmptySlotWhileTheChestStackIsInFlight() {
        pickup(1);
        acknowledge();
        bag.mainInventory[9] = new ItemStack(coal.getItem(), 64);
        complete();
        assertEquals(2, sent);
        assertEquals(48, chest.getStackInSlot(19).stackSize);
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertEquals(0, fetch.getTotalFetchedCount());
        assertFalse(fetch.sessionResult().hasAnyPhysicalTransfer());
        assertEquals(0, fetch.remainingUnits(key));
        assertNull(bag.getItemStack());
    }

    private ProductionJob fetchingJob() throws Exception {
        var input = IngredientSpec.consumed(key, 1);
        var recipe = new RecipeStep("test", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                List.of(input), List.of(input), false, key, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(key, 1), List.of());
        var job = new ProductionJob(ProductionPlan.ok(key, 1, List.of(stage), Map.of(), Map.of(), null));
        var step = ProductionJob.class.getDeclaredField("activeStep");
        step.setAccessible(true);
        step.set(job, fetch);
        return job;
    }

    @Test void manualPauseDuringReturnFreezesTheNextClickUntilExplicitResume() throws Exception {
        pickup(3);
        acknowledge();
        bag.mainInventory[9] = new ItemStack(new Item(), 1, 7);
        var job = fetchingJob();
        var recover = ProductionJob.class.getDeclaredMethod("recoverCursor", Minecraft.class);
        recover.setAccessible(true);
        assertEquals(true, recover.invoke(job, mc));
        job.tick(mc);
        assertEquals(2, sent);
        job.pauseByUser(mc);
        acknowledge();
        for (int i = 0; i < 50; i++) job.tick(mc);
        assertTrue(job.isUserPaused());
        assertTrue(job.isReturningCursor());
        assertEquals(2, sent);
        assertEquals(47, bag.getItemStack().stackSize);
        assertEquals(0, fetch.getTotalFetchedCount());
        job.resumeFromPause();
        for (int i = 0; i < 50 && job.isReturningCursor(); i++) {
            acknowledge();
            job.tick(mc);
        }
        assertFalse(job.isReturningCursor());
        complete();
        assertEquals(3, fetch.getTotalFetchedCount());
        assertEquals(45, chest.getStackInSlot(19).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void missingPickupReceiptCannotStartAnAutomaticReturn() {
        pickup(1);
        receipts.reset();
        assertNull(fetch.recoverCursor(mc));
        assertEquals(1, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
    }

    @Test void replacedChestDuringReturnDoesNotReceiveTheRemainder() {
        pickup(1);
        acknowledge();
        var recovery = fetch.recoverCursor(mc);
        assertNotNull(recovery);
        assertFalse(recovery.tick(mc));
        acknowledge();
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(new TileEntityChest());
        assertThrows(ClickReceipts.Hold.class, () -> recovery.tick(mc));
        assertEquals(2, sent);
        assertEquals(47, bag.getItemStack().stackSize);
        assertEquals(0, fetch.getTotalFetchedCount());
    }

    @Test void resumedWithdrawalUsesThePartialReceiptOnce() {
        pickup(7);
        acknowledge();
        for (int t = 0; t < 15 && sent == 1; t++) fetch.tick(mc);
        acknowledge();
        int received = StorageFetchAction.countInPlayerMainInv(mc, key);
        assertTrue(received > 0 && received < 7);
        finishReturn(fetch.recoverCursor(mc));
        assertFalse(fetch.hasPendingTransfer());
        // 光标归位已经把剩余的需求放入背包，不能再取一轮。
        assertEquals(7, fetch.getTotalFetchedCount());
        assertEquals(StorageFetchAction.VisitOutcome.DONE, fetch.visitOutcome());
        complete();
        assertEquals(StorageFetchAction.VisitOutcome.DONE, fetch.visitOutcome());
        assertEquals(7, fetch.getTotalFetchedCount());
        assertEquals(Map.of(key, 7), fetch.sessionResult().itemsTakenFromTarget());
        assertEquals(7, StorageFetchAction.countInPlayerMainInv(mc, key));
        assertEquals(41, chest.getStackInSlot(19).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void pauseBeforeFirstAckDefersTheStartedSplitUntilResume() throws Exception {
        pickup(1);
        var job = fetchingJob();
        job.pauseByUser(mc);
        for (int i = 0; i < 10; i++) job.tick(mc);
        assertEquals(1, sent);
        for (int i = 0; i < 35; i++) {
            acknowledge();
            job.tick(mc);
        }
        assertTrue(job.isUserPaused());
        assertEquals(1, sent);
        assertNotNull(bag.getItemStack());
        job.resumeFromPause();
        complete();
        assertNull(bag.getItemStack());
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertEquals(1, StorageFetchAction.countInPlayerMainInv(mc, key));
        assertEquals(3, sent);
        assertEquals(1, fetch.getTotalFetchedCount());
    }

    @Test void wholeStackInBagAfterReopenIsCreditedOnceAfterSync() {
        var transfers = RecordedTransfer.capture(() -> {
            pickup(1);
            fetch.pauseSplit();
            reopen(48);
            for (int i = 0; i < 8; i++) assertEquals(RUNNING, fetch.tick(mc));
            assertEquals(1, fetch.remainingUnits(key));
            ChestWindowSync.applied(window, 91, 90);
            complete();
        });
        assertEquals(List.of(new RecordedTransfer("FETCH", key.canonicalKey(), 48, "item")), transfers);
        assertEquals(0, fetch.remainingUnits(key));
        assertEquals(48, fetch.getTotalFetchedCount());
        assertEquals(Map.of(key, 48), fetch.sessionResult().itemsTakenFromTarget());
        assertEquals(48, bag.mainInventory[20].stackSize);
        assertEquals(1, sent);
    }

    @Test void allReturnedReplansWithoutReplayingOldClicks() {
        pickup(1);
        fetch.pauseSplit();
        reopen(0);
        ChestWindowSync.applied(window, 91, 90);
        complete();
        assertEquals(4, sent);
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertEquals(1, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void onlyMissingAmountIsTakenAfterPartialReturn() {
        pickup(4);
        fetch.pauseSplit();
        reopen(3);
        ChestWindowSync.applied(window, 91, 90);
        complete();
        assertEquals(44, chest.getStackInSlot(19).stackSize);
        assertEquals(4, fetch.getTotalFetchedCount());
        assertEquals(4, StorageFetchAction.countInPlayerMainInv(mc, key));
    }

    @Test void manualPlacementInOriginalWindowDiscardsQueuedClicks() {
        pickup(1);
        fetch.pauseSplit();
        acknowledge();
        window.slotClick(65, 0, 0, player);
        fetch.finishPausedSplit(mc);
        complete();
        assertEquals(1, sent);
        assertEquals(48, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void changedTargetDuringPauseDoesNotSwapOrOverwrite() {
        pickup(1);
        fetch.pauseSplit();
        acknowledge();
        // 原版玩家槽从第 9 格开始。占满所有可用目标格，避免假定自动选槽顺序。
        for (int i = 0; i < 36; i++) bag.mainInventory[i] = new ItemStack(new Item());
        for (int i = 0; i < 15; i++) fetch.finishPausedSplit(mc);
        assertEquals(1, sent);
        assertEquals(48, bag.getItemStack().stackSize);
        assertThrows(ClickReceipts.Hold.class, () -> fetch.tick(mc));
    }

    @Test void differentChestAtSameCoordinatesCannotAuthorizeRecovery() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        ChestWindowSync.applied(window, 91, 90);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(new TileEntityChest());
        assertThrows(ClickReceipts.Hold.class, () -> fetch.tick(mc));
        assertEquals(1, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
    }

    private void expectReview() {
        ChestWindowSync.applied(window, 91, 90);
        assertThrows(ClickReceipts.Hold.class, () -> {
            for (int i = 0; i < 45; i++) fetch.tick(mc);
        });
        assertEquals(1, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
        assertEquals(1, fetch.remainingUnits(key));
    }

    @Test void sameAmountWithDifferentTagsIsNotDelivery() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        var tag = new NBTTagCompound();
        tag.setInteger("variant", 5);
        bag.mainInventory[20].setTagCompound(tag);
        expectReview();
    }

    @Test void noCreditForAnUnconfirmedPickupEvenIfBothTotalsMatch() {
        pickup(1);
        fetch.pauseSplit();
        receipts.reset();
        confirmed = sent;
        reopen(48);
        expectReview();
    }

    @Test void unrelatedMovementCannotIncreaseTheConfirmedPickup() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        chest.getStackInSlot(20).stackSize--;
        bag.mainInventory[20].stackSize++;
        expectReview();
    }

    @Test void withoutExplicitPauseOverdeliveryStillStopsTheOrder() {
        pickup(1);
        reopen(48);
        expectReview();
    }

    @Test void cancelAfterContainerReplacementDoesNotCloseTheNextWindow() {
        pickup(1);
        acknowledge();
        window.slotClick(19, 0, 0, player);
        assertNull(bag.getItemStack());
        player.openContainer = new ContainerChest(bag, new InventoryBasic("other", false, 27));
        player.openContainer.windowId = 98;
        fetch.cancel(mc);
        verify(player, never()).closeScreen();
    }

    @Test void cancellationPreservesConfirmedFluidInMillibucketsAndExcludesPendingItems() {
        var water = ItemKey.fluid("water");
        fetch = new StorageFetchAction(pos, Map.of(water, 1500, key, 3));
        open(89);
        var transfers = RecordedTransfer.capture(() -> {
            fetch.beginStorageMove(water, 500, 2, 1500);
            assertEquals(RUNNING, fetch.confirmStorageMove(2000));
            assertEquals(RUNNING, fetch.confirmStorageMove(2000));
            assertEquals(DONE, fetch.confirmStorageMove(2000));
            assertEquals(StorageFetchAction.VisitOutcome.PARTIAL, fetch.visitOutcome());
            assertTrue(fetch.visitDetail(fetch.visitOutcome()).contains(key.canonicalKey() + "×3"));
            fetch.beginStorageMove(key, 0, 3, 3);
            fetch.cancel(mc);
        });
        assertEquals(List.of(new RecordedTransfer("FETCH", water.canonicalKey(), 1500, "mB")), transfers);
        var result = fetch.sessionResult();
        assertFalse(result.isOk());
        assertEquals(Map.of("water", 1500), result.fluidsDrainedMb());
        assertTrue(result.itemsTakenFromTarget().isEmpty());
        assertEquals(2, fetch.getTotalFetchedCount());
    }
}
