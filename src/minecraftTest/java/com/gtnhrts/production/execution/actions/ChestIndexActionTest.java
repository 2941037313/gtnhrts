package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChestIndexActionTest {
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

    @Test void longApproachRenewsTimeoutOnlyWhenGettingCloser() {
        var check = ChestIndexAction.inspect(mc, targets);
        when(walk.approachingStorage()).thenReturn(true);
        mc.thePlayer.posX = a.x - 50;
        tick(check, 105);
        mc.thePlayer.posX += 20;
        tick(check, 105);
        assertEquals(a, check.highlighted(mc, false));
        assertFalse(check.manual());
        // 在刚经过的两格间来回走，不能反复续期。
        for (int i = 0; i < 100; ++i) {
            mc.thePlayer.posX = a.x - 30 - i % 2;
            check.tick(mc);
        }
        assertFalse(check.manual());
        assertEquals(b, check.highlighted(mc, false));
        verify(walk).cancel(mc);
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
