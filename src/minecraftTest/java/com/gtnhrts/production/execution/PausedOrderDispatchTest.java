package com.gtnhrts.production.execution;

import com.gtnhrts.FailureLog;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PausedOrderDispatchTest {
    @Test void onlyTheCurrentMovingCycleCanExtendAnOccupiedMachineWait() throws Exception {
        var machine = hammer(new BlockPos3(14, 76, 37));
        var dispatch = new MachineDispatch(null, new boolean[0], Map.of());
        set(dispatch, "blockedCandidate", machine);
        var readings = mock(WorkshopObservations.class);
        var sample = mock(MachineReading.Sample.class);
        try (var observations = mockStatic(WorkshopObservations.class)) {
            observations.when(WorkshopObservations::get).thenReturn(readings);
            when(readings.sample(machine)).thenReturn(sample);
            when(sample.remainingTicks(anyLong())).thenReturn(160L, 300L);
            assertEquals(2400, dispatch.waitLimit(2399, 2400));
            assertEquals(2580, dispatch.waitLimit(2400, 2400));
            assertEquals(2580, dispatch.waitLimit(2580, 2400));
            verify(readings, times(1)).sample(machine);
            set(dispatch, "blockedByPort", true);
            assertEquals(2400, dispatch.waitLimit(2400, 2400));
            set(dispatch, "blockedByPort", false);
            when(readings.sample(machine)).thenReturn(null);
            assertEquals(2400, dispatch.waitLimit(2400, 2400));
        }
    }

    @Test void parkedAndPausedOrdersKeepTheirOwnTreeWhenTheNextOrderStarts() {
        var schedule = new QueueSchedule();
        var row = new ProductionQueue.QueueEntry(ItemKey.of("test:circuit"), null, 4, null);
        var plan = ProductionPlan.ok(row.target, 4, List.of(), Map.of(), Map.of(), null);
        row.setLastPlan(plan);
        var job = mock(ProductionJob.class);
        var time = mock(com.gtnhrts.production.recipe.ProductionTimeline.class);
        when(job.getPlan()).thenReturn(plan);
        when(job.started()).thenReturn(true);
        when(job.timeline()).thenReturn(time);
        var order = new JobRecoveryManager.RecoverySnapshot(row.target, 4, 0, true, List.of(), 1).bind(row.entryId);
        schedule.park(new QueueSchedule.Worker(job, order));
        assertSame(time, schedule.progress(plan));
        schedule.pause(row.entryId, job);
        schedule.resetWorkers();
        assertTrue(schedule.hasPausedTree(row));
        assertSame(time, schedule.progress(plan));
        assertNull(schedule.progress(ProductionPlan.ok(row.target, 4, List.of(), Map.of(), Map.of(), null)));
        schedule.resume(row.entryId);
        assertNull(schedule.progress(plan));
    }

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

    private static WorldStation hammer(BlockPos3 pos) {
        return new WorldStation(pos, StationType.GT_SINGLEBLOCK, "gt.recipe.hammer", "Hammer", 1, 102, -1,
                0, false, List.of("gt:steam_hp"), List.of(), List.of(), List.of(), List.of());
    }

    @Test void discardKeepsTheActualMachineAndSideBoxButDoesNotRestoreTheOldOrder(@TempDir Path dir) throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        set(mc, "mcDataDir", dir.toFile());
        var queue = new ProductionQueue();
        var recovery = isolated(JobRecoveryManager.class);
        var registry = spy(isolated(StationRegistry.class));
        var press = hammer(new BlockPos3(7, 76, 38));
        var box = press.pos.offset(1, 0, 0);
        var ingot = ItemKey.of("test:steel");
        var physical = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 5, 12);
        var plate = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(physical);
        var recipe = new RecipeStep("hammer", RecipeStep.Kind.GT_MACHINE, press.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(ingot, 1)), List.of(), false, plate, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, press, 640, 640, Map.of(ingot, 640), List.of());
        var run = new ActiveMachineRun(stage, press, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.reservedDestinations.add(box);
        TaskManager.get();
        try (var client = mockStatic(Minecraft.class);
             var queues = mockStatic(ProductionQueue.class, CALLS_REAL_METHODS);
             var saves = mockStatic(JobRecoveryManager.class, CALLS_REAL_METHODS);
             var files = mockStatic(StorageCacheStore.class);
             var stations = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var navigation = mockStatic(NavigationEngine.class);
             var log = mockStatic(FailureLog.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            queues.when(ProductionQueue::get).thenReturn(queue);
            saves.when(JobRecoveryManager::get).thenReturn(recovery);
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("dispatch");
            stations.when(StationRegistry::get).thenReturn(registry);
            doReturn(press).when(registry).getRecoveryStation(press.pos);
            doReturn(press).when(registry).getStationAt(press.pos);
            navigation.when(NavigationEngine::get).thenReturn(mock(NavigationEngine.class, RETURNS_DEEP_STUBS));
            var tasks = isolated(TaskManager.class);
            queue.addNewEntryWithPinnedRecipe(plate, null, 640, null);
            var row = queue.getSelectedEntry();
            var job = mock(ProductionJob.class);
            when(job.heldInputs()).thenReturn(new com.gtnhrts.production.execution.actions.MachineInputLoans());
            when(job.recoveryRuns()).thenReturn(List.of(run));
            foreground(tasks, row, job);
            recovery.saveSnapshotDirect(mc, new JobRecoveryManager.RecoverySnapshot(plate, 640, 0, false,
                    List.of(press.pos), 1).bind(row.entryId));
            ItemMovements.machine(ItemMovements.Action.LOAD, ingot, 640, true, press.pos, 0, 10);
            tasks.discardProductionEntry(row.entryId);
            recovery.clearMemoryCache();
            assertNull(recovery.load(mc));
            assertTrue(queue.isEmpty());
            assertEquals(java.util.Set.of(box), registry.priorStorage(java.util.Set.of(plate)));
            var visited = new java.util.HashSet<MaterialSearch.Visit>();
            var panel = ItemKey.of("test:panel");
            var assemble = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                    List.of(IngredientSpec.consumed(plate, 1)), List.of(), false, panel, 1, List.of());
            com.gtnhrts.production.recipe.IRecipeSource source = key -> key.equals(panel) ? List.of(assemble)
                    : key.equals(plate) ? List.of(recipe) : List.of();
            var next = ProductionPlanner.plan(panel, 8, Map.of(ingot, 8), List.of(press), source);
            assertTrue(next.success, next.summary);
            var wanted = MaterialSearch.intermediates(next, Map.of());
            assertEquals(Map.of(plate, 8), wanted);
            var fresh = new ProductionQueue.QueueEntry(panel, null, 8, null);
            fresh.setUseStock(plate, false);
            assertTrue(MaterialSearch.intermediates(next, queue.getEffectivePinnedRecipes(fresh)).isEmpty());
            fresh.setUseStock(plate, true);
            assertNull(MaterialSearch.next(wanted, visited, java.util.Set.of(press.pos), Map.of()));
            assertTrue(MaterialSearch.next(wanted, visited, java.util.Set.of(), Map.of()).findingMaterials());
            assertNull(MaterialSearch.next(wanted, visited, java.util.Set.of(), Map.of()));
            // 走开工的真实入口，成功计划也必须先回访。机器已空时，下一轮只查该外接箱。
            var pending = Class.forName(TaskManager.class.getName() + "$PendingQueuePlan");
            var ctor = pending.getDeclaredConstructors()[0];
            ctor.setAccessible(true);
            var request = ctor.newInstance(mc, fresh, null, null, 8);
            set(request, "plannedStations", List.of(press));
            var check = TaskManager.class.getDeclaredMethod("checkShortage", Minecraft.class, pending, String.class,
                    ProductionPlan.class, Map.class, ItemKey.class, Map.class);
            check.setAccessible(true);
            doReturn(List.of(WorldStation.storage(box, "output"))).when(registry).inspectionStations(any(), any());
            assertEquals(true, check.invoke(tasks, mc, request, fresh.entryId, next, Map.of(), null, Map.of()));
            var harvest = TaskManager.class.getDeclaredField("activeCleanupOrRecovery");
            harvest.setAccessible(true);
            assertNotNull(harvest.get(tasks));
            harvest.set(tasks, null);
            registry.inspectedOutput(press.pos, plate);
            assertEquals(true, check.invoke(tasks, mc, request, fresh.entryId, next, Map.of(), null, Map.of()));
            var index = TaskManager.class.getDeclaredField("activeChestIndex");
            index.setAccessible(true);
            assertNotNull(index.get(tasks));
            index.set(tasks, null);
            // Simulate tickAutomation consuming the completed check, including its per-plan exclusion.
            set(request, "checkedBoxes", new java.util.HashSet<>(List.of(box)));
            registry.inspectedOutput(box, null);
            assertEquals(false, check.invoke(tasks, mc, request, fresh.entryId, next, Map.of(), null, Map.of()));
            assertNull(MaterialSearch.next(wanted, new java.util.HashSet<>(), java.util.Set.of(), Map.of()));
            assertTrue(registry.terminalStock().isEmpty());
            var chest = new net.minecraft.inventory.InventoryBasic("output", false, 9);
            chest.setInventorySlotContents(0, physical);
            var window = new net.minecraft.inventory.ContainerChest(mc.thePlayer.inventory, chest);
            window.windowId = 8;
            com.gtnhrts.interaction.window.ChestWindowSync.applied(window, 8, window.inventorySlots.size());
            try (var loader = mockStatic(Loader.class)) {
                client.when(Minecraft::getMinecraft).thenReturn(null);
                assertTrue(registry.recordInspectedInventory(box, window));
            }
            var stock = new java.util.HashMap<>(registry.terminalStock());
            assertEquals(Map.of(plate, 5), stock);
            stock.put(ingot, 8);
            var replanned = ProductionPlanner.plan(panel, 8, stock, List.of(press), source);
            assertTrue(replanned.success, replanned.summary);
            assertEquals(3, replanned.stages.stream().filter(s -> s.recipe.primaryOutput.equals(plate))
                    .mapToInt(s -> s.expectedOutputCount).sum());
            assertEquals(Map.of(plate, 3), MaterialSearch.intermediates(replanned, Map.of()));
            run.collectedOutput = run.stage.expectedOutputCount;
            JobRecoveryManager.rememberLocations(List.of(run));
            assertFalse(registry.pendingOutput(press, plate));
            assertTrue(registry.pendingOutputs(wanted.keySet(), java.util.Set.of(), false).isEmpty());
            registry.invalidateStorageSnapshot(box);
            assertTrue(registry.terminalStock().isEmpty());
        }
    }

    @Test void oldPlateCanFreeTheOnlyIngotForAnotherBranch() {
        var ingot = ItemKey.of("test:steel");
        var plate = ItemKey.of("test:plate");
        var panel = ItemKey.of("test:panel");
        var press = hammer(new BlockPos3(7, 76, 38));
        var hammer = new RecipeStep("hammer", RecipeStep.Kind.GT_MACHINE, press.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(ingot, 1)), List.of(), false, plate, 1, List.of());
        var assemble = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                List.of(IngredientSpec.consumed(plate, 1), IngredientSpec.consumed(ingot, 1)),
                List.of(), false, panel, 1, List.of());
        com.gtnhrts.production.recipe.IRecipeSource source = key -> key.equals(panel) ? List.of(assemble)
                : key.equals(plate) ? List.of(hammer) : List.of();
        var next = ProductionPlanner.plan(panel, 1, Map.of(ingot, 1), List.of(press), source);
        assertFalse(next.success);
        assertTrue(next.rootTree.children.stream().anyMatch(child -> child.item.equals(plate) && !child.missing));
        assertEquals(Map.of(plate, 1), MaterialSearch.intermediates(next, Map.of()));
        var ready = ProductionPlanner.plan(panel, 1, Map.of(ingot, 1, plate, 1), List.of(press), source);
        assertTrue(ready.success, ready.summary);
        assertTrue(MaterialSearch.intermediates(ready, Map.of()).isEmpty());
        assertEquals(1, ready.stages.size());
    }

    @Test void revisitNeedsProgressForTheRequestedProductAndEndsWhenTheGapCloses() {
        var press = hammer(new BlockPos3(7, 76, 38));
        var plate = ItemKey.of("test:plate");
        var ingot = ItemKey.of("test:ingot");
        var visited = new java.util.HashSet<MaterialSearch.Visit>();
        var registry = mock(StationRegistry.class);
        var readings = mock(WorkshopObservations.class);
        try (var stations = mockStatic(StationRegistry.class);
             var observations = mockStatic(WorkshopObservations.class)) {
            stations.when(StationRegistry::get).thenReturn(registry);
            observations.when(WorkshopObservations::get).thenReturn(readings);
            when(registry.getRecoveryStation(press.pos)).thenReturn(press);
            when(readings.observedControllers()).thenReturn(java.util.Set.of(press.pos));
            var sample = mock(MachineReading.Sample.class);
            when(readings.sample(press)).thenReturn(sample);
            var expected = new MachineReading.Content(plate, 8, null);
            var work = new MachineReading.Work(true, true, 40, 100, false, false, false);
            when(sample.current()).thenReturn(new MachineReading(MachineReading.Source.LOCAL, System.currentTimeMillis(),
                    work, null, null, List.of(), List.of(), List.of(expected)));
            var need = Map.of(plate, 3);
            assertNull(MaterialSearch.next(need, visited, java.util.Set.of(), Map.of()));
            assertNull(MaterialSearch.revisit(need, visited, java.util.Set.of(), Map.of()));
            when(sample.remainingTicks(anyLong())).thenReturn(60L);
            assertNull(MaterialSearch.revisit(Map.of(ingot, 1), visited, java.util.Set.of(), Map.of()));
            assertNull(MaterialSearch.revisit(Map.of(), visited, java.util.Set.of(), Map.of()));
            assertNull(MaterialSearch.revisit(need, visited, java.util.Set.of(press.pos), Map.of()));
            assertNotNull(MaterialSearch.revisit(need, visited, java.util.Set.of(), Map.of()));
            assertNull(MaterialSearch.revisit(need, visited, java.util.Set.of(), Map.of()));
        }
    }

    @Test void inlineRestartParksTheSameRunUntilItsScheduledReadback() throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var station = hammer(new BlockPos3(7, 76, 38));
        var iron = ItemKey.of("test:iron");
        var plate = ItemKey.of("test:plate");
        var recipe = new RecipeStep("hammer", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(iron, 1)), List.of(), false, plate, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(iron, 1), List.of());
        var run = new ActiveMachineRun(stage, station, 0);
        run.remainingItemsToLoad.put(iron, 0);
        run.loadedOnce = true;
        run.restartVisits = 1;
        var action = mock(com.gtnhrts.production.execution.actions.MachineProcessAction.class);
        when(action.getRun()).thenReturn(run);
        when(action.mayHaveInputsInMachine()).thenReturn(true);
        when(action.tick(mc)).thenReturn(IExecutionStep.Status.DONE);
        when(action.yieldingRestart()).thenReturn(true);
        try (var client = mockStatic(Minecraft.class);
             var loader = mockStatic(Loader.class);
             var gt = mockStatic(GtMachineInspector.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            var job = new ProductionJob(ProductionPlan.ok(plate, 1, List.of(stage), Map.of(), Map.of(), null));
            set(job, "activeStep", action);
            set(job, "activeStepStageIdx", 0);
            job.tick(mc);
            assertEquals(ProductionJob.State.RUNNING, job.getState());
            assertEquals(List.of(run), job.getRunningRunsSnapshot());
            assertEquals(101, run.oldBatchWake);
            assertFalse(run.isReadyForVisit(mc, 100));
            assertTrue(run.isReadyForVisit(mc, 101));
            assertFalse(run.isComplete());
            assertEquals(0, run.remainingItemsToLoad.get(iron));
            assertNull(job.getHighlightedTarget());
        }
    }

    @Test void heldHammerReservesPowerUntilKnownIdleAndDoesNotMaskMissingIron() throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var free = hammer(new BlockPos3(7, 76, 38));
        var p = new BlockPos3(14, 76, 37);
        var held = hammer(p);
        var iron = ItemKey.of("test:iron");
        var plate = ItemKey.of("test:plate");
        var recipe = new RecipeStep("hammer", RecipeStep.Kind.GT_MACHINE, free.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(iron, 1)), List.of(), false, plate, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, free, 1, 1, Map.of(iron, 1), List.of());
        var plan = ProductionPlan.ok(plate, 1, List.of(stage), Map.of(), Map.of(), null);
        var schedule = new QueueSchedule();
        var peer = new ActiveMachineRun(stage, held, 0);
        schedule.pause("other", List.of(peer));
        var registry = mock(StationRegistry.class);
        var access = mock(StorageAccessConfig.class);
        var tile = mock(TileEntity.class);
        when(mc.theWorld.blockExists(p.x, p.y, p.z)).thenReturn(true);
        when(mc.theWorld.getTileEntity(p.x, p.y, p.z)).thenReturn(tile);
        when(registry.getStations()).thenReturn(List.of(free, held));
        var budget = new GtMachineInspector.PowerBudget(1, 1, 120, 120, 2, 128, 0, 0, 0, 0, 0, List.of());
        when(registry.getLastPowerBudget()).thenReturn(budget);
        when(access.isPublicStationPermitted(any(), any())).thenReturn(true);
        when(access.canOperateDirectly(any())).thenReturn(true);
        try (var client = mockStatic(Minecraft.class);
             var stations = mockStatic(StationRegistry.class);
             var rules = mockStatic(StorageAccessConfig.class);
             var loader = mockStatic(Loader.class);
             var gt = mockStatic(GtMachineInspector.class, CALLS_REAL_METHODS)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            stations.when(StationRegistry::get).thenReturn(registry);
            rules.when(StorageAccessConfig::get).thenReturn(access);
            gt.when(() -> GtMachineInspector.observedActivity(tile, held.metaTileId)).thenReturn(true);
            gt.when(() -> GtMachineInspector.inspectPowerBudget(eq(mc.theWorld), any(), any())).thenReturn(budget);
            var missing = new ProductionJob(plan);
            missing.queueContext(schedule.singleOrder(), false);
            missing.tick(mc);
            assertFalse(missing.taskReport().reason().contains("L/t"));
            when(registry.collectAvailableStock(mc.thePlayer)).thenAnswer(c -> new java.util.HashMap<>(Map.of(iron, 1)));
            when(registry.collectPlayerInventoryStock(mc.thePlayer)).thenAnswer(c -> new java.util.HashMap<>(Map.of(iron, 1)));
            var job = new ProductionJob(plan);
            var earlier = mock(ProductionJob.class);
            when(earlier.getRunningMachineCount()).thenReturn(1);
            when(earlier.recoveryRuns()).thenReturn(List.of(peer));
            var queue = new QueueSchedule();
            queue.park(new QueueSchedule.Worker(earlier, new JobRecoveryManager.RecoverySnapshot(
                    plate, 1, 0, false, List.of(), 1).bind("other")));
            job.queueContext(queue.context(List.of("other", "current"), "current"), true);
            set(job, "waitingForPeerTicks", RtsConfig.machineWaitTimeoutTicks - 1);
            job.tick(mc);
            assertEquals(ProductionJob.State.RUNNING, job.getState());
            assertTrue(job.taskReport().reason().contains("128 > 120 L/t"));
            job.queueContext(schedule.singleOrder(), false);
            for (int tick = 0; tick < 61; tick++) job.tick(mc);
            assertEquals(ProductionJob.State.RUNNING, job.getState());
            assertTrue(job.taskReport().reason().contains("128 > 120 L/t"), job::getCurrentStepText);
            gt.when(() -> GtMachineInspector.observedActivity(tile, held.metaTileId)).thenReturn(null);
            job.tick(mc);
            assertTrue(job.taskReport().reason().contains("L/t"));
            var timeout = new ProductionJob(plan);
            timeout.queueContext(schedule.singleOrder(), false);
            set(timeout, "waitingForPeerTicks", RtsConfig.machineWaitTimeoutTicks - 1);
            timeout.tick(mc);
            assertEquals(ProductionJob.State.FAILED, timeout.getState());
            assertTrue(timeout.taskReport().reason().contains("128 > 120 L/t"));
            gt.when(() -> GtMachineInspector.observedActivity(tile, held.metaTileId)).thenReturn(false);
            try (var walks = mockConstruction(WalkAndOpenAction.class,
                    (walk, context) -> when(walk.tick(mc)).thenReturn(IExecutionStep.Status.RUNNING))) {
                job.tick(mc);
                assertFalse(job.yieldedDispatch(), job::getCurrentStepText);
                assertEquals(free.pos, job.getHighlightedTarget());
                verify(walks.constructed().get(0)).tick(mc);
            }
        }
    }

    @Test void waitingStartsFollowIdsAndDeletingTheChosenRowDoesNotStartItsNeighbour() {
        var queue = new ProductionQueue();
        var board = new ProductionQueue.QueueEntry(ItemKey.of("test:board"), null, 1);
        var casing = new ProductionQueue.QueueEntry(ItemKey.of("test:casing"), null, 4);
        var other = new ProductionQueue.QueueEntry(casing.target, null, 2);
        queue.enqueueDraft(board);
        queue.enqueueDraft(casing);
        queue.enqueueDraft(other);
        var requests = new java.util.LinkedHashSet<>(List.of(casing.entryId, other.entryId));
        queue.discardEntry(casing.entryId);
        assertEquals(queue.indexOfEntryId(other.entryId), TaskManager.takeRequestedOrder(queue, requests));
        assertEquals(-1, TaskManager.takeRequestedOrder(queue, requests));
        assertSame(board, queue.getEntries().get(0));
    }

    @ParameterizedTest @ValueSource(strings = {"queue", "nei", "tree", "idleTree"})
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
            if (entry.equals("idleTree")) {
                var board = new ProductionQueue.QueueEntry(ItemKey.of("test:board"), null, 1);
                var casing = new ProductionQueue.QueueEntry(ItemKey.of("test:casing"), null, 4, "assemble");
                queue.enqueueDraft(board);
                assertTrue(tasks.enqueueDraftOrStart(casing));
                assertEquals(List.of(board, casing), queue.getEntries());
                assertTrue(tasks.isExecutingEntry(casing));
                assertFalse(tasks.isExecutingEntry(board));
                assertFalse(tasks.isRunningQueue());
                assertEquals("assemble", casing.getPinnedRecipeOverride());
                return;
            }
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
            when(job.getPlan()).thenReturn(ProductionPlan.ok(belts, 16, List.of(), Map.of(), Map.of(), null));
            when(job.heldInputs()).thenReturn(new com.gtnhrts.production.execution.actions.MachineInputLoans());
            when(job.transfers()).thenReturn(new OrderTransfers());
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
