package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.execution.TaskManager.StockCheck;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.Chunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChestIndexActionTest {
    @Test void stockReportSeparatesARealEmptyReadingFromASilentContainer() {
        var last = new StationRegistry.StorageEvidence(StationRegistry.Confidence.HISTORICAL, "WINDOW", 100, true);
        var partial = new StationRegistry.StorageEvidence(StationRegistry.Confidence.RECENT, "WAILA", 200, false);
        var empty = new StationRegistry.StorageEvidence(StationRegistry.Confidence.CONFIRMED, "MTEGUI", 250, true);
        var none = new StationRegistry.StorageEvidence(StationRegistry.Confidence.UNKNOWN, "", 0, false);
        assertEquals(StockCheckReport.Result.KEPT, StockCheckReport.classify(last, last, false, false));
        assertEquals(StockCheckReport.Result.UPDATED, StockCheckReport.classify(last, empty, true, false));
        assertEquals(StockCheckReport.Result.PARTIAL, StockCheckReport.classify(last, partial, false, false));
        assertEquals(StockCheckReport.Result.SYNCED, StockCheckReport.classify(empty, empty, false, true));
        assertEquals(StockCheckReport.Result.UNKNOWN, StockCheckReport.classify(none, none, false, false));
    }
    private final BlockPos3 a = new BlockPos3(4, 64, 7);
    private final BlockPos3 b = a.offset(4, 0, 0);
    private final List<WorldStation> targets = List.of(WorldStation.storage(a, "A"), WorldStation.storage(b, "B"));
    private final WorldClient world = mock(WorldClient.class);
    private final Minecraft mc = mock(Minecraft.class);
    private final WalkAndOpenAction walk = mock(WalkAndOpenAction.class);
    private final StorageAccessConfig access = StorageAccessConfig.get();
    private MockedStatic<WalkAndOpenAction> walks;

    @BeforeEach void setUp() throws ReflectiveOperationException {
        // 无游戏进程，世界身份只在内存中生效。
        assertNull(Minecraft.getMinecraft());
        access.ensureLoadedFor("inspection-test", 0);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = world;
        mc.thePlayer.posX = a.x;
        mc.thePlayer.posY = a.y;
        mc.thePlayer.posZ = a.z;
        var provider = World.class.getField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderSurface());
        var chunk = mock(Chunk.class);
        chunk.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(0, 0)).thenReturn(chunk);
        when(world.blockExists(anyInt(), anyInt(), anyInt())).thenReturn(true);
        placeChest(a);
        placeChest(b);
        walks = mockStatic(WalkAndOpenAction.class);
        walks.when(() -> WalkAndOpenAction.storage(any(), any(), any())).thenReturn(walk);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.RUNNING);
    }

    private void placeChest(BlockPos3 pos) {
        var tile = new TileEntityChest();
        tile.setWorldObj(world);
        when(world.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
    }

    @AfterEach void tearDown() {
        if (walks != null) walks.close();
        StationRegistry.get().clear();
        access.clearMemory();
    }

    private void tick(ChestIndexAction action, int ticks) {
        for (int i = 0; i < ticks; i++) action.tick(mc);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,true", "false,true", "true,false", "false,false"})
    void rebuildingTheOpeningTileDoesNotHandOffOrSkipAnyTab(boolean barrel, boolean explicit) {
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var original = placeStorage(a, barrel);
        net.minecraft.inventory.Container open = barrel
                ? new ganymedes01.etfuturum.inventory.ContainerChestGeneric(bag,
                        (ganymedes01.etfuturum.tileentities.TileEntityBarrel) original)
                : new binnie.core.craftgui.minecraft.ContainerCraftGUI(bag,
                        (binnie.core.machines.TileEntityMachine) original);
        open.windowId = 7;
        var registry = spy(StationRegistry.get());
        doNothing().when(registry).ensureDiskCacheLoaded(mc);
        var check = explicit ? ChestIndexAction.inspect(mc, targets) : new ChestIndexAction(targets);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE, IExecutionStep.Status.RUNNING);
        try (var windows = mockStatic(HeadlessContainerHelper.class);
             var game = mockStatic(Minecraft.class);
             var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            stores.when(StationRegistry::get).thenReturn(registry);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(open);
            check.tick(mc);
            if (!barrel) {
                tick(check, 55);
                assertFalse(check.manual());
                assertFalse(registry.hasCachedStorage(a));
            }
            original.invalidate();
            if (barrel) when(world.getBlockMetadata(a.x, a.y, a.z)).thenReturn(8);
            placeStorage(a, barrel);
            ChestWindowSync.applied(open, 7, open.inventorySlots.size());
            tick(check, 14);
            assertFalse(check.manual());
            assertEquals(barrel ? 27 : 400, registry.getKnownFreeSlots(a));
            if (explicit) assertEquals(b, check.highlighted(mc, false));
            else assertTrue(check.getStatusText().contains(b.toString()));
        }
    }

    private net.minecraft.tileentity.TileEntity placeStorage(BlockPos3 pos, boolean barrel) {
        net.minecraft.tileentity.TileEntity tile = barrel
                ? new ganymedes01.etfuturum.tileentities.TileEntityBarrel()
                : new binnie.core.machines.TileEntityMachine();
        tile.xCoord = pos.x;
        tile.yCoord = pos.y;
        tile.zCoord = pos.z;
        tile.setWorldObj(world);
        when(world.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        return tile;
    }

    @Test void oldWindowOwnerNeedNotBeMarkedInvalidButCannotChangePositionWorldOrCapacity() {
        var old = placeStorage(a, false);
        var opening = OpeningInventory.capture(old, a);
        var live = (binnie.core.machines.TileEntityMachine) placeStorage(a, false);
        assertTrue(CompartmentProxyHelper.sameCompartment(old, live));
        assertTrue(opening.matches(live));
        live.capacity--;
        assertFalse(CompartmentProxyHelper.sameCompartment(old, live));
        assertFalse(opening.matches(live));
        live.capacity++;
        live.xCoord++;
        assertFalse(CompartmentProxyHelper.sameCompartment(old, live));
        assertFalse(opening.matches(live));
        live.xCoord--;
        live.setWorldObj(mock(WorldClient.class));
        assertFalse(CompartmentProxyHelper.sameCompartment(old, live));
        assertFalse(opening.matches(live));
        assertFalse(opening.matches(placeStorage(a, true)));
    }

    @Test void singleInspectionRechecksAccessAndNeverQueuesTheOtherStorage() throws Exception {
        var tasks = mock(TaskManager.class, CALLS_REAL_METHODS);
        var registry = spy(StationRegistry.get());
        doReturn(targets.get(0)).when(registry).discoveredAt(a);
        doReturn(targets.get(1)).when(registry).discoveredAt(b);
        doNothing().when(registry).refreshClientSyncedStorageAt(world, b);
        access.setTransferMode(b, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        try (var claims = mockStatic(ServerUtilitiesClaims.class);
             var game = mockStatic(Minecraft.class);
             var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var sync = mockStatic(StorageDrawerBridge.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            stores.when(StationRegistry::get).thenReturn(registry);
            claims.when(ServerUtilitiesClaims::blockedReason).thenReturn("");
            doReturn(true).when(tasks).terminalBusy();
            assertEquals(StockCheck.UNAVAILABLE, tasks.checkStorage(b));
            doReturn(false).when(tasks).terminalBusy();
            assertEquals(StockCheck.UNAVAILABLE, tasks.checkStorage(b));
            access.clearMemory();
            access.ensureLoadedFor("inspection-single", 0);
            mc.thePlayer.posX += 4096;
            assertEquals(StockCheck.UNAVAILABLE, tasks.checkStorage(b));
            mc.thePlayer.posX = a.x;
            sync.when(() -> StorageDrawerBridge.isClientSyncedStorage(any())).thenReturn(true);
            assertEquals(StockCheck.SYNCED, tasks.checkStorage(b));
            verify(registry).refreshClientSyncedStorageAt(world, b);
            sync.reset();
            assertEquals(StockCheck.STARTED, tasks.checkStorage(b));
            assertTrue(tasks.getLastNotice().contains("B"));
            var field = TaskManager.class.getDeclaredField("activeChestIndex");
            field.setAccessible(true);
            var check = (ChestIndexAction) field.get(tasks);
            tick(check, 5);
            assertEquals(b, check.highlighted(mc, false));
            assertTrue(check.skip(mc, false));
            check.tick(mc);
            assertTrue(check.isDone());
            verify(registry, never()).scanAroundPlayer();
        }
    }

    @Test void stageRecheckStopsBeforeWalkingWhenPlayerSuppliesTheEntireGap() {
        var ore = ItemKey.of("test:rutile");
        var registry = spy(StationRegistry.get());
        doReturn(targets).when(registry).inspectionStations(eq(world), any());
        doReturn(Map.of(ore, 64)).when(registry).collectAvailableStock(mc.thePlayer);
        doReturn(16).when(registry).getStoredCountIn(b, ore);
        try (var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var find = mockStatic(FindItBridge.class);
             var bag = mockStatic(com.gtnhrts.production.execution.JobRecoveryManager.class)) {
            stores.when(StationRegistry::get).thenReturn(registry);
            bag.when(() -> com.gtnhrts.production.execution.JobRecoveryManager.countTargetInInventory(mc, ore))
                    .thenReturn(64, 192);
            var check = ChestIndexAction.recheckStage(mc, Map.of(ore, 128), java.util.Set.of(b), java.util.Set.of());
            assertNotNull(check);
            assertEquals(IExecutionStep.Status.DONE, check.tick(mc));
            walks.verify(() -> WalkAndOpenAction.storage(any(), any(), any()), never());
            verify(registry, never()).scanAroundPlayer();
        }
    }

    @Test void automaticRecheckNeedsAConcreteLeadEvenForNearbyUnknownOrConflictingTanks() {
        var salt = ItemKey.of("test:salt");
        var chlorine = ItemKey.fluid("chlorine");
        var registry = spy(StationRegistry.get());
        doReturn(targets).when(registry).inspectionStations(eq(world), any());
        doReturn(Map.of(salt, 11328)).when(registry).collectAvailableStock(mc.thePlayer);
        doReturn(new StationRegistry.StorageEvidence(StationRegistry.Confidence.CONFLICT, "WINDOW", 1, true))
                .when(registry).storageEvidence(any());
        try (var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS); var find = mockStatic(FindItBridge.class)) {
            stores.when(StationRegistry::get).thenReturn(registry);
            assertNull(ChestIndexAction.recheckStage(mc, Map.of(salt, 61), java.util.Set.of(), java.util.Set.of()));
            doReturn(11000).when(registry).getStoredCountIn(b, chlorine);
            doReturn(true).when(registry).isStorageCacheOlderThan(b, 10000);
            var need = Map.of(chlorine, 640000);
            try (var reads = mockConstruction(StationRead.class)) {
                var check = ChestIndexAction.verifyIntermediate(mc, need, java.util.Set.of());
                assertNotNull(check);
                check.tick(mc);
                verify(reads.constructed().get(0)).storage(b);
                assertEquals(java.util.Set.of(b), check.unreadSources());
                walks.verify(() -> WalkAndOpenAction.storage(any(), any(), any()), never());
                check.cancel(mc);
            }
            assertNull(ChestIndexAction.verifyIntermediate(mc, need, java.util.Set.of(b)));
        }
    }

    @Test void aShortageQueriesItsKnownSourceWithoutWalkingAndStopsWhenTheBagHasEnough() {
        ItemKey cable = new ItemKey("test:cable", 0);
        var registry = spy(StationRegistry.get());
        doReturn(targets).when(registry).inspectionStations(eq(world), any());
        doReturn(new StationRegistry.StorageEvidence(StationRegistry.Confidence.CONFIRMED, "WINDOW", 1, true))
                .when(registry).storageEvidence(any());
        doReturn(1).when(registry).getStoredCountIn(b, cable);
        doReturn(Map.of(cable, 1)).when(registry).collectAvailableStock(mc.thePlayer);
        try (var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var find = mockStatic(FindItBridge.class);
             var wireless = mockStatic(UnifiedStorageBridge.class)) {
            stores.when(StationRegistry::get).thenReturn(registry);
            var check = ChestIndexAction.recheck(mc, Map.of(cable, 15), java.util.Set.of());
            assertNotNull(check);
            check.tick(mc);
            assertFalse(check.isDone());
            assertTrue(check.checkedSources().isEmpty());
            doReturn(new StationRegistry.StorageEvidence(StationRegistry.Confidence.CONFIRMED, "LOCAL",
                    System.currentTimeMillis(), true)).when(registry).storageEvidence(b);
            check.tick(mc);
            assertEquals(java.util.Set.of(b), check.checkedSources());
            check.cancel(mc);
            var next = ChestIndexAction.recheck(mc, Map.of(cable, 15), java.util.Set.of());
            doReturn(Map.of(cable, 16)).when(registry).collectAvailableStock(mc.thePlayer);
            assertEquals(IExecutionStep.Status.DONE, next.tick(mc));
            walks.verify(() -> WalkAndOpenAction.storage(any(), any(), any()), never());
        }
    }

    @Test void temporaryBoxIsCheckedBeforeUnknownStorageButItsOldReceiptIsNotStock() {
        var ingot = ItemKey.of("test:ingot");
        var plate = ItemKey.of("test:plate");
        var registry = spy(StationRegistry.get());
        doReturn(targets).when(registry).inspectionStations(eq(world), any());
        doReturn(new StationRegistry.StorageEvidence(StationRegistry.Confidence.HISTORICAL, "WINDOW", 1, true))
                .when(registry).storageEvidence(any());
        doReturn(Map.of()).when(registry).collectAvailableStock(mc.thePlayer);
        registry.rememberMove(b, plate, 64, false);
        registry.rememberMove(b, plate, -64, false);
        mc.thePlayer.posX = a.x - 10;
        try (var stores = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var find = mockStatic(FindItBridge.class);
             var wireless = mockStatic(UnifiedStorageBridge.class)) {
            stores.when(StationRegistry::get).thenReturn(registry);
            var used = Map.of(plate, 8);
            doReturn(Map.of(b, Map.of(plate, 64))).when(registry).getStorageContentsSnapshot();
            assertNull(ChestIndexAction.verifyRecorded(mc, used, Map.of(plate, 72), java.util.Set.of()));
            assertNull(ChestIndexAction.verifyRecorded(mc, used, Map.of(plate, 64), java.util.Set.of(b)));
            var verify = ChestIndexAction.verifyRecorded(mc, used, Map.of(plate, 64), java.util.Set.of());
            assertNotNull(verify);
            when(world.getTileEntity(b.x, b.y, b.z)).thenReturn(null);
            tick(verify, 3);
            assertTrue(verify.isDone());
            assertEquals(java.util.Set.of(b), verify.unreadSources());
            assertFalse(verify.unverified().isEmpty());
            placeChest(b);
            doReturn(Map.of()).when(registry).getStorageContentsSnapshot();
            var check = ChestIndexAction.recheck(mc, Map.of(ingot, 8), java.util.Set.of(),
                    java.util.Set.of(ingot, plate), java.util.Set.of());
            assertEquals(IExecutionStep.Status.RUNNING, check.tick(mc));
            tick(check, 25);
            assertTrue(check.checkedSources().contains(b));
            walks.verify(() -> WalkAndOpenAction.storage(any(), any(), any()), never());
            assertTrue(registry.collectAvailableStock(mc.thePlayer).isEmpty());
            check.cancel(mc);
        }
    }

    @Test void shortageSearchContinuesUntilTheRequestedQuantityHasBeenFound() {
        ItemKey cable = new ItemKey("test:cable", 0);
        ItemKey wire = new ItemKey("test:wire", 0);
        var hints = List.of(cable, wire);
        var required = Map.of(cable, 16, wire, 8);
        assertEquals(0, ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(
                hints, 0, Map.of(cable, 1, wire, 8), required));
        assertEquals(1, ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(
                hints, 0, Map.of(cable, 16, wire, 7), required));
        assertEquals(-1, ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(
                hints, 0, Map.of(cable, 16, wire, 8), required));
    }

    @Test void skipIsOneShotAndAnImmediateSecondKeyCannotRemoveTheNextTarget() {
        ChestIndexAction check = ChestIndexAction.inspect(mc, targets);
        tick(check, 5);
        assertEquals(a, check.highlighted(mc, false));
        assertTrue(check.getStatusText().contains("1/2"));
        assertTrue(check.getStatusText().contains(a.toString()));
        assertTrue(check.skip(mc, false));
        verify(walk).cancel(mc);
        assertFalse(check.skip(mc, true));
        check.tick(mc);
        assertEquals(b, check.highlighted(mc, false));
        assertTrue(check.getStatusText().contains("2/2"));
        assertFalse(check.skip(mc, true));
        assertTrue(access.removedPositions(true).isEmpty());
        tick(check, 5);
        assertTrue(check.skip(mc, true));
        check.tick(mc);
        assertTrue(check.isDone());
        assertEquals(java.util.Set.of(b), access.removedPositions(true));
        assertFalse(check.skip(mc, true));

        ChestIndexAction fallback = new ChestIndexAction(targets);
        tick(fallback, 5);
        assertFalse(fallback.skip(mc, true));
        assertNull(fallback.highlighted(mc, false));
        assertFalse(access.removed(a, true));
    }

    @Test void noPathSkipsOnlyThisVisitWithoutWaitingForPlayerOrRemovingTheChest() {
        var check = ChestIndexAction.inspect(mc, targets);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.FAILED, IExecutionStep.Status.RUNNING);
        when(walk.failedBeforeOpen()).thenReturn(true);
        check.tick(mc);
        assertFalse(check.manual());
        check.tick(mc);
        assertEquals(b, check.highlighted(mc, false));
        assertTrue(access.removedPositions(true).isEmpty());
        var retry = ChestIndexAction.inspect(mc, targets);
        retry.tick(mc);
        assertEquals(a, retry.highlighted(mc, false));
    }

    @Test void crossingAChunkDoesNotMoveTheInspectionCenterOrBypassNewRestrictions() {
        var check = ChestIndexAction.inspect(mc, targets);
        tick(check, 5);
        assertTrue(check.skip(mc, false));
        mc.thePlayer.posX = 33;
        check.tick(mc);
        assertEquals(b, check.highlighted(mc, false));
        access.setTransferMode(b, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        check.tick(mc);
        assertNull(check.highlighted(mc, false));
        assertFalse(check.manual());
        check.tick(mc);
        assertTrue(check.isDone());
    }

    @Test void distantManualInspectionFinishesInPlaceWhenTheServerDoesNotReply() {
        var check = ChestIndexAction.inspect(mc, targets);
        mc.thePlayer.posX = a.x - 50;
        tick(check, 105);
        assertTrue(check.isDone());
        assertTrue(check.checkedSources().isEmpty());
        assertFalse(check.manual());
        walks.verify(() -> WalkAndOpenAction.storage(any(), any(), any()), never());
    }

    @Test void stalledOpenReleasesControlAndTimesOutWithoutEndingTheBatch() {
        ChestIndexAction check = ChestIndexAction.inspect(mc, targets);
        tick(check, InspectionVisit.AUTO_TICKS + 1);
        assertTrue(check.manual());
        verify(walk).cancel(mc);
        tick(check, InspectionVisit.MANUAL_TICKS);
        verify(walk, times(InspectionVisit.AUTO_TICKS)).tick(mc);
        assertTrue(check.manual());
        check.tick(mc);
        assertFalse(check.manual());
        assertFalse(check.isDone());
        check.tick(mc);
        assertEquals(b, check.highlighted(mc, false));
        assertTrue(access.removedPositions(true).isEmpty());
    }

    @Test void anOpenedWindowThatNeverSyncsHandsOffInsteadOfPublishingAnEmptyChest() {
        ChestIndexAction check = ChestIndexAction.inspect(mc, targets);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE);
        try (var windows = mockStatic(HeadlessContainerHelper.class)) {
            var placeholder = window();
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(placeholder);
            tick(check, 40);
            assertTrue(check.manual());
            assertEquals(a, check.highlighted(mc, false));
            assertFalse(StationRegistry.get().hasCachedStorage(a));
            verify(walk).cancel(mc);
        }
    }

    @Test void wirelessStorageIsNeverHighlightedOrRemovedWithThePhysicalChestKey() {
        var terminal = WorldStation.storage(WorldStation.AE2_WIRELESS_POS, "AE2");
        ChestIndexAction check = ChestIndexAction.inspect(mc, List.of(terminal));
        try (var wireless = mockStatic(UnifiedStorageBridge.class);
             var windows = mockStatic(HeadlessContainerHelper.class)) {
            wireless.when(() -> UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc)).thenReturn(1);
            tick(check, 6);
            wireless.verify(() -> UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc));
            assertFalse(check.isDone());
            assertNull(check.highlighted(mc, false));
            assertFalse(check.skip(mc, true));
            assertTrue(access.removedPositions(true).isEmpty());
            verifyNoInteractions(walk);
        }
    }

    @Test void manualTakeoverOnlyContinuesAfterCorrectPlayerWindowHasPublishedStock() {
        ChestIndexAction check = ChestIndexAction.inspect(mc, targets);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.FAILED, IExecutionStep.Status.RUNNING);
        check.tick(mc);
        assertTrue(check.manual());
        verify(walk).cancel(mc);
        try (var windows = mockStatic(HeadlessContainerHelper.class)) {
            windows.when(() -> HeadlessContainerHelper.isPlayerOwnedWindow(mc)).thenReturn(true);
            var wrong = window();
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(wrong);
            check.playerClicked(mc, b);
            check.playerOpened(mc, wrong);
            ChestWindowSync.applied(wrong, 7, wrong.inventorySlots.size());
            check.tick(mc);
            assertTrue(check.manual());
            assertFalse(check.skip(mc, true));
            assertFalse(StationRegistry.get().hasCachedStorage(a));

            var correct = window();
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(correct);
            check.playerClicked(mc, a);
            check.playerOpened(mc, correct);
            check.tick(mc);
            assertTrue(check.manual());
            ChestWindowSync.applied(correct, 7, correct.inventorySlots.size());
            check.tick(mc);
            assertFalse(check.manual());
            assertEquals(27, StationRegistry.get().getKnownFreeSlots(a));
            windows.verify(() -> HeadlessContainerHelper.closeServerContainerSafely(mc), never());
        }
        check.tick(mc);
        assertEquals(b, check.highlighted(mc, false));
    }

    private ContainerChest window() {
        var open = new ContainerChest(new InventoryPlayer(null), new InventoryBasic("container.chest", false, 27));
        open.windowId = 7;
        return open;
    }

    @Test void worldDimensionWorkspaceOrReplacementInvalidatesAnOldTarget() {
        ChestIndexAction check = ChestIndexAction.inspect(mc, targets);
        tick(check, 5);
        mc.thePlayer.dimension = -1;
        assertFalse(check.skip(mc, true));
        mc.thePlayer.dimension = 0;
        mc.theWorld = mock(WorldClient.class);
        assertFalse(check.skip(mc, true));
        mc.theWorld = world;
        access.ensureLoadedFor("different-workspace", 0);
        assertFalse(check.skip(mc, true));
        access.ensureLoadedFor("inspection-test", 0);
        placeChest(b);
        assertTrue(check.skip(mc, false));
        tick(check, 2);
        assertTrue(check.isDone());
        verify(walk, times(5)).tick(mc);
        assertTrue(access.removedPositions(true).isEmpty());
    }

    @Test void cancelAfterReplacementDoesNotCloseTheNewWindowEvenWithSameId() {
        var check = ChestIndexAction.inspect(mc, targets);
        when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE);
        try (var windows = mockStatic(HeadlessContainerHelper.class)) {
            var original = window();
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(original);
            check.tick(mc);
            verify(walk).delegateWindowClosingToSession();
            var replacement = window();
            assertEquals(original.windowId, replacement.windowId);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(replacement);
            check.cancel(mc);
            verify(walk).cancel(mc);
            windows.verify(() -> HeadlessContainerHelper.closeServerContainerSafely(mc), never());
        }
    }
}
