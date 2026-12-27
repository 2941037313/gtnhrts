package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ChestWindowSync;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkRange;
import com.gtnhrts.world.WorldStation;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class InspectionVisitTest {
    private final BlockPos3 a = new BlockPos3(4, 64, 7);
    private final BlockPos3 b = a.offset(1, 0, 0);
    private final World world = mock(World.class);
    private final TileEntityChest chest = new TileEntityChest();
    private StorageAccessConfig rules;
    private File file;

    @BeforeEach void prepare(@TempDir File dir) {
        file = new File(dir, "workspace.properties");
        rules = StorageAccessConfig.createIsolatedForTest(file);
        var chunk = mock(Chunk.class);
        chunk.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(0, 0)).thenReturn(chunk);
        when(world.blockExists(anyInt(), anyInt(), anyInt())).thenReturn(true);
        chest.setWorldObj(world);
        when(world.getTileEntity(a.x, a.y, a.z)).thenReturn(chest);
    }

    private InspectionVisit start() {
        InspectionVisit visit = InspectionVisit.start(world, a, rules, a);
        assertNotNull(visit);
        return visit;
    }

    private ContainerChest open(String name, int size) {
        var window = new ContainerChest(new InventoryPlayer(null), new InventoryBasic(name, false, size));
        window.windowId = 7;
        return window;
    }

    private void sync(ContainerChest window) {
        ChestWindowSync.applied(window, window.windowId, window.inventorySlots.size());
    }

    @Test void eachChestGetsItsOwnTimeoutAndSkippingOnceLeavesNoMark() {
        var visit = start();
        assertFalse(visit.canSkip());
        for (int i = 0; i < InspectionVisit.AUTO_TICKS; i++) assertFalse(visit.tickExpired());
        assertTrue(visit.tickExpired());
        visit.handOff();
        assertTrue(visit.canSkip());
        assertEquals(15, visit.secondsLeft());
        for (int i = 0; i < InspectionVisit.MANUAL_TICKS; i++) assertFalse(visit.tickExpired());
        assertTrue(visit.tickExpired());
        assertFalse(rules.removed(a, true));
        var next = start();
        assertFalse(next.manual());
        assertFalse(next.tickExpired());
        next.handOff();
        assertFalse(next.exclude(world, rules, a));
        assertFalse(file.exists());
    }

    @Test void manualReadNeedsActualTargetUseAndThisWindowsCompleteInventory() {
        var visit = start();
        visit.handOff();
        var window = open("container.chest", 27);
        sync(window);
        visit.playerClicked(a);
        visit.playerOpened(window);
        assertFalse(visit.inventoryReady(window)); // 开窗前收到的旧库存不能复用
        visit.playerClicked(b);
        visit.playerOpened(window);
        assertFalse(visit.inventoryReady(window));
        visit.playerClicked(a);
        visit.playerClicked(b);
        visit.playerOpened(window);
        assertFalse(visit.inventoryReady(window));

        var target = open("container.chest", 27);
        visit.playerClicked(a);
        target.windowId = 0;
        visit.playerOpened(target);
        target.windowId = 7;
        assertFalse(visit.inventoryReady(window));
        assertFalse(visit.inventoryReady(target));
        ChestWindowSync.applied(target, 7, 27);
        assertFalse(visit.inventoryReady(target));
        sync(target);
        assertTrue(visit.inventoryReady(target)); // 包含服务端明确同步的空箱
        target.windowId++;
        sync(target);
        assertFalse(visit.inventoryReady(target));
        sync(window);
        visit.playerOpened(window);
        assertFalse(visit.inventoryReady(window)); // 旧交互不能复用
    }

    @Test void staleClickWrongNameOrSizeCannotPublish() {
        var visit = start();
        visit.handOff();
        var wrong = open("another", 27);
        visit.playerClicked(a);
        visit.playerOpened(wrong);
        sync(wrong);
        assertFalse(visit.inventoryReady(wrong));
        wrong = open("container.chest", 54);
        visit.playerClicked(a);
        visit.playerOpened(wrong);
        sync(wrong);
        assertFalse(visit.inventoryReady(wrong));
        visit.playerClicked(a);
        for (int i = 0; i < 51; i++) visit.tickExpired();
        var late = open("container.chest", 27);
        visit.playerOpened(late);
        sync(late);
        assertFalse(visit.inventoryReady(late));
    }

    @Test void exclusionPersistsAndRestoreKeepsOldTransferRestrictions() {
        rules.setTransferMode(a, StorageAccessConfig.TransferMode.FETCH_ONLY);
        var visit = start();
        visit.handOff();
        for (int i = 0; i < 5; i++) visit.tickExpired();
        assertTrue(visit.exclude(world, rules, a));
        var loaded = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(loaded.removedPositions(true).contains(a));
        assertNull(InspectionVisit.start(world, a, loaded, a));
        loaded.setRemoved(java.util.List.of(a), true, false);
        loaded = StorageAccessConfig.createIsolatedForTest(file);
        assertNotNull(InspectionVisit.start(world, a, loaded, a));
        assertFalse(loaded.isStorageWritable(a, a));
    }

    @Test void permissionsReplacementChunkAndWorldAreRecheckedBeforeRemoval() {
        var visit = start();
        visit.handOff();
        for (int i = 0; i < 5; i++) visit.tickExpired();
        assertFalse(visit.exclude(mock(World.class), rules, a));
        assertFalse(visit.exclude(world, rules, a.offset(1000, 0, 0)));
        rules.addBlacklistBlock(a);
        assertFalse(visit.exclude(world, rules, a));
        rules.removeBlacklistBlock(a);
        when(world.blockExists(b.x, b.y, b.z)).thenReturn(false);
        assertFalse(visit.exclude(world, rules, a));
        when(world.blockExists(b.x, b.y, b.z)).thenReturn(true);
        when(world.getTileEntity(a.x, a.y, a.z)).thenReturn(new TileEntityChest());
        assertFalse(visit.exclude(world, rules, a));
        when(world.blockExists(a.x, a.y, a.z)).thenReturn(false);
        assertFalse(visit.exclude(world, rules, a));
        assertTrue(rules.removedPositions(true).isEmpty());
        assertNull(InspectionVisit.start(world, WorldStation.AE2_WIRELESS_POS, rules, a));
        assertNull(InspectionVisit.start(world, new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0), rules, a));
    }

    @Test void unloadedNeighborCannotTurnABorderChestIntoASafeSingleChest() {
        BlockPos3 edge = new BlockPos3(15, 64, 7);
        when(world.getTileEntity(edge.x, edge.y, edge.z)).thenReturn(chest);
        var neighbor = mock(Chunk.class);
        neighbor.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(1, 0)).thenReturn(neighbor);
        var walk = new WalkAndOpenAction(edge, "投料");
        assertTrue(walk.canOpenChest(world, rules));
        var visit = InspectionVisit.start(world, edge, rules, edge);
        assertNotNull(visit);
        for (int i = 0; i < 5; i++) visit.tickExpired();
        neighbor.isChunkLoaded = false;
        assertTrue(world.blockExists(16, 64, 7));
        assertFalse(walk.canOpenChest(world, rules));
        assertFalse(visit.valid(world, rules, edge));
        var empty = mock(EmptyChunk.class);
        empty.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(1, 0)).thenReturn(empty);
        assertFalse(walk.canOpenChest(world, rules));
        assertFalse(visit.exclude(world, rules, edge));
        assertNull(InspectionVisit.start(world, edge, rules, edge));
        assertTrue(rules.removedPositions(true).isEmpty());
    }

    @Test void openingRechecksBothTheLivePairAndTeamRangeAfterWalking() {
        var edge = new BlockPos3(15, 64, 7);
        var far = edge.offset(1, 0, 0);
        var chunk = mock(Chunk.class);
        chunk.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(1, 0)).thenReturn(chunk);
        var block = mock(Block.class);
        when(world.getBlock(edge.x, edge.y, edge.z)).thenReturn(block);
        when(world.getTileEntity(edge.x, edge.y, edge.z)).thenReturn(chest);
        var access = mock(StorageAccessConfig.class);
        when(access.inStorageRange(edge, null)).thenReturn(true);
        var walk = WalkAndOpenAction.storage(edge, "取料", null);
        assertTrue(walk.canOpenChest(world, access));

        // 出发时是单箱，抵达前跨区块拼箱。未重扫时，即使旧单箱仍在范围内也不能开。
        when(world.getBlock(far.x, far.y, far.z)).thenReturn(block);
        when(world.getTileEntity(far.x, far.y, far.z)).thenReturn(new TileEntityChest());
        assertFalse(walk.canOpenChest(world, access));
        when(access.chestPartner(edge)).thenReturn(far);
        when(access.inStorageRange(edge, null)).thenReturn(false);
        assertFalse(walk.canOpenChest(world, access));
        when(access.inStorageRange(edge, null)).thenReturn(true);
        assertTrue(walk.canOpenChest(world, access));
        when(world.getTileEntity(far.x, far.y, far.z)).thenReturn(null);
        assertFalse(walk.canOpenChest(world, access));
    }

    @Test void claimCheckAppliesOnlyToPhysicalAutomaticVisitsAndCancelsBeforeTheClick() throws Exception {
        var access = mock(StorageAccessConfig.class);
        var nearby = WorkChunks.following(WorkRange.THREE);
        var claimed = nearby.withClaims(Set.of(WorkChunks.Cell.at(a)));
        var storage = WalkAndOpenAction.storage(a, "ME", null);
        var apiary = WalkAndOpenAction.automatic(a, "Apiary", null);
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = mock(WorldClient.class);
        var navigation = mock(NavigationEngine.class);
        try (var config = mockStatic(StorageAccessConfig.class); var nav = mockStatic(NavigationEngine.class);
             var windows = mockStatic(HeadlessContainerHelper.class)) {
            config.when(StorageAccessConfig::get).thenReturn(access);
            nav.when(NavigationEngine::get).thenReturn(navigation);
            when(access.workChunks()).thenReturn(nearby);
            assertTrue(WalkAndOpenAction.automatic(a.offset(512, 0, 0), "Apiary", null).hasTeamAccess());
            when(access.workChunks()).thenReturn(claimed);
            assertTrue(storage.hasTeamAccess());
            assertTrue(apiary.hasTeamAccess());
            assertFalse(WalkAndOpenAction.automatic(a.offset(16, 0, 0), "Apiary", null).hasTeamAccess());

            // 快捷栏全是可放置方块。模拟借用 9 号空格，发右键前领地失效。
            var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
            var block = new ItemBlock(mock(Block.class));
            for (int i = 0; i < 9; i++) bag.mainInventory[i] = new ItemStack(block);
            windows.when(() -> HeadlessContainerHelper.swapMainInventoryToHotbar(mc, 9, 8)).thenAnswer(call -> {
                bag.currentItem = 8;
                bag.mainInventory[9] = bag.mainInventory[8];
                bag.mainInventory[8] = null;
                return true;
            });
            windows.when(() -> HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, 9)).thenReturn(9);
            var select = WalkAndOpenAction.class.getDeclaredMethod("selectSafeInteractionHotbarSlot", Minecraft.class);
            select.setAccessible(true);
            assertEquals(Boolean.TRUE, select.invoke(apiary, mc));
            when(access.workChunks()).thenReturn(nearby.withClaims(Set.of()));
            assertTrue(new WalkAndOpenAction(a, "手动核验").hasTeamAccess());
            assertTrue(WalkAndOpenAction.storage(WorldStation.AE2_WIRELESS_POS, "ME", null).hasTeamAccess());
            assertTrue(WalkAndOpenAction.storage(new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0),
                    "背包", null).hasTeamAccess());
            assertEquals(IExecutionStep.Status.FAILED, storage.tick(mc));
            var phase = WalkAndOpenAction.class.getDeclaredField("phase");
            phase.setAccessible(true);
            phase.set(apiary, java.util.Arrays.stream(phase.getType().getEnumConstants())
                    .filter(value -> value.toString().equals("OPENING")).findFirst().orElseThrow());
            assertEquals(IExecutionStep.Status.FAILED, apiary.tick(mc));
            verify(navigation).cancel();
            verify(navigation, never()).input();
            windows.verify(() -> HeadlessContainerHelper.closeServerContainerSafely(mc));
            windows.verify(() -> HeadlessContainerHelper.playerInventoryWindowClick(mc, 9, 8, 2));
        }
    }

    @Test void doubleChestAcceptsEitherHalfOnlyWhileThePairMatches() {
        var access = mock(StorageAccessConfig.class);
        when(access.chestPartner(a)).thenReturn(b);
        when(access.chestPartner(b)).thenReturn(a);
        when(access.isStorageReadable(a, a)).thenReturn(true);
        when(access.isStorageReadable(b, a)).thenReturn(true);
        var second = new TileEntityChest();
        second.setWorldObj(world);
        var block = mock(Block.class);
        when(world.getBlock(a.x, a.y, a.z)).thenReturn(block);
        when(world.getBlock(b.x, b.y, b.z)).thenReturn(block);
        when(world.getTileEntity(b.x, b.y, b.z)).thenReturn(second);
        var visit = InspectionVisit.start(world, a, access, a);
        assertNotNull(visit);
        visit.handOff();
        for (int i = 0; i < 5; i++) visit.tickExpired();
        var window = open("container.chestDouble", 54);
        visit.playerClicked(b);
        visit.playerOpened(window);
        sync(window);
        assertTrue(visit.inventoryReady(window));
        when(access.isStorageReadable(b, a)).thenReturn(false);
        assertFalse(visit.valid(world, access, a));
        when(access.isStorageReadable(b, a)).thenReturn(true);
        when(world.blockExists(b.x, b.y, b.z)).thenReturn(false);
        assertFalse(visit.valid(world, access, a));
        assertFalse(visit.exclude(world, access, a));
    }
}
