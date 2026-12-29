package com.gtnhrts.production.execution;

import com.gtnhrts.FailureLog;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageCacheStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PausedOrderDispatchTest {
    private static void set(Object owner, String field, Object value) throws Exception {
        var f = owner.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(owner, value);
    }

    private static <T> T isolated(Class<T> type) throws Exception {
        var ctor = type.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void foreground(TaskManager tasks, ProductionQueue.QueueEntry row, ProductionJob job) throws Exception {
        set(tasks, "pendingPlan", null);
        set(tasks, "activeQueueEntryId", row.entryId);
        set(tasks, "activeJob", job);
        set(tasks, "activeOrder", new JobRecoveryManager.RecoverySnapshot(row.target, row.getCount(),
                0, false, List.of(), 1).bind(row.entryId));
    }

    @ParameterizedTest @ValueSource(strings = {"queue", "nei", "tree"})
    void pausedFlasksStayOnDiskAndOutOfBeltDispatchUntilExplicitResume(String entry, @TempDir Path dir)
            throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        set(mc, "mcDataDir", dir.toFile());
        var queue = new ProductionQueue();
        var recovery = isolated(JobRecoveryManager.class);
        var flasks = ItemKey.of("test:flasks");
        var belts = ItemKey.of("test:belts");
        TaskManager.get(); // Initialize the application singleton before substituting the test queue.
        try (var client = mockStatic(Minecraft.class);
             var queues = mockStatic(ProductionQueue.class, CALLS_REAL_METHODS);
             var saves = mockStatic(JobRecoveryManager.class, CALLS_REAL_METHODS);
             var files = mockStatic(StorageCacheStore.class);
             var stations = mockStatic(StationRegistry.class);
             var navigation = mockStatic(NavigationEngine.class);
             var scans = mockStatic(ClientWarmupManager.class);
             var notices = mockStatic(MuoniumIslandBridge.class);
             var toasts = mockStatic(Builder3DHud.GlobalToastBus.class);
             var log = mockStatic(FailureLog.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            queues.when(ProductionQueue::get).thenReturn(queue);
            saves.when(JobRecoveryManager::get).thenReturn(recovery);
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("dispatch");
            stations.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            navigation.when(NavigationEngine::get).thenReturn(mock(NavigationEngine.class, RETURNS_DEEP_STUBS));
            scans.when(ClientWarmupManager::get).thenReturn(mock(ClientWarmupManager.class));
            var tasks = isolated(TaskManager.class);
            queue.addNewEntryWithPinnedRecipe(flasks, null, 64, null);
            var first = queue.getEntries().get(0);
            var recipe = new RecipeStep("flask", RecipeStep.Kind.GT_MACHINE, "assembler", 1, -1, 20,
                    List.of(), List.of(), false, flasks, 1, List.of());
            var stage = new ProductionPlan.PlannedStage(0, recipe, null, 64, 64, Map.of(), List.of());
            foreground(tasks, first, new ProductionJob(ProductionPlan.ok(flasks, 64, List.of(stage), Map.of(), Map.of(), null)));
            if (entry.equals("nei")) tasks.togglePauseOrStopFromHotkey();
            else assertTrue(tasks.pauseActiveJob());
            assertTrue(tasks.userPaused(first.entryId));
            assertFalse(tasks.willAppendOrder());
            assertFalse(tasks.willQueueEntryWait());
            assertTrue(switch (entry) {
                case "queue" -> tasks.startQueueEntry(queue.addNewEntryWithPinnedRecipe(belts, null, 16, null));
                case "nei" -> tasks.enqueueOrStart(belts, null, 16, null);
                default -> tasks.enqueueDraftOrStart(new ProductionQueue.QueueEntry(belts, null, 16));
            });
            var second = queue.getEntries().get(1);
            assertFalse(tasks.isRunningQueue());
            assertTrue(tasks.isExecutingEntry(second));
            assertFalse(tasks.isExecutingEntry(first));
            assertTrue(tasks.isQuantityLocked(first));
            assertTrue(tasks.userPaused(first.entryId));
            var job = mock(ProductionJob.class);
            when(job.getState()).thenReturn(ProductionJob.State.RUNNING);
            when(job.freeForQueue()).thenReturn(true);
            when(job.completionText(16)).thenReturn("done");
            when(job.yieldedDispatch()).thenReturn(true);
            foreground(tasks, second, job);
            recovery.saveSnapshotDirect(mc, new JobRecoveryManager.RecoverySnapshot(belts, 16, 0, false,
                    List.of(), 2).bind(second.entryId));
            recovery.clearMemoryCache();
            assertEquals(64, recovery.loadForOrder(mc, first.entryId).computeRemaining(64));
            var tick = TaskManager.class.getDeclaredMethod("tickAutomation", Minecraft.class);
            tick.setAccessible(true);
            tick.invoke(tasks, mc);
            assertSame(job, tasks.getActiveJob());
            assertTrue(tasks.userPaused(first.entryId));
            when(job.getState()).thenReturn(ProductionJob.State.COMPLETED);
            tick.invoke(tasks, mc);
            verify(job, times(2)).tickOrder(mc, false);
            assertEquals(List.of(first), queue.getEntries());
            assertTrue(tasks.userPaused(first.entryId));
            assertFalse(tasks.isExecutingEntry(first));
            assertFalse(tasks.isRunningQueue());
            assertEquals(first.entryId, recovery.load(mc).entryId);
            assertFalse(tasks.startQueueProduction());
            assertTrue(tasks.userPaused(first.entryId));
            if (entry.equals("nei")) tasks.togglePauseOrStopFromHotkey();
            else assertTrue(entry.equals("queue") ? tasks.startQueueEntry(0) : tasks.resumeInterruptedJob());
            assertFalse(tasks.userPaused(first.entryId));
            assertTrue(tasks.isExecutingEntry(first));
        }
    }
}
