package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MultiblockProcessAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.WorkshopObservations;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionHudTest {
    private static final ItemKey ORE = ItemKey.of("test:ore"), METAL = ItemKey.of("test:metal");

    private static PlannedStage stage(int index, ItemKey output, int count, RecipeStep.Kind kind, Set<Integer> deps) {
        var recipe = new RecipeStep("test" + index, kind, "gt.recipe.blastfurnace", 2, -1, 600,
                List.of(IngredientSpec.consumed(ORE, 1)), List.of(), false, output, 1, List.of());
        var pos = new BlockPos3(index, 64, 0);
        var station = new WorldStation(pos, StationType.GT_MULTIBLOCK, recipe.machineId, recipe.recipeId, 2, 0, -1);
        return new PlannedStage(index, recipe, station, count, count, Map.of(ORE, count), List.of(), deps);
    }

    private static ProductionJob job(ItemKey target, int count, PlannedStage... stages) {
        return new ProductionJob(ProductionPlan.ok(target, count, List.of(stages), Map.of(),
                Map.of(target, 999), null));
    }

    private static void set(Object object, String name, Object value) throws Exception {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private static TaskManager manager(ProductionJob job, int prior, int total) throws Exception {
        var constructor = TaskManager.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var tasks = constructor.newInstance();
        set(tasks, "activeOrder", new JobRecoveryManager.RecoverySnapshot(job.getPlan().target, total,
                999, false, List.of(), 1).receivedTarget(prior));
        set(tasks, "activeJob", job);
        return tasks;
    }

    private static ActiveMachineRun run(PlannedStage s, int count) {
        var run = new ActiveMachineRun(s, 0);
        run.remainingItemsToLoad.clear();
        run.loadedOnce = true;
        run.collectedOutput = count;
        return run;
    }

    @Test void freshOutputCanWakeTheVisitButCannotIssueAReceiptOrReuseAnOldReading() {
        var run = run(stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of()), 0);
        long now = System.currentTimeMillis();
        var full = sample(now, 2, 20, List.of());
        run.observeReading(new MachineReading.Sample(full, null, true), now);
        assertFalse(run.isReadyForVisit(null, 1));
        run.observeReading(new MachineReading.Sample(full, null, false), now);
        assertTrue(run.isReadyForVisit(null, 1));
        assertTrue(run.isReadyToCollectNow(null, 1));
        assertEquals(0, run.ticksToOutputCheck(1));
        assertEquals(0, run.collectedOutput);
        run.finishVisit(2);
        run.observeReading(new MachineReading.Sample(full, null, false), now);
        assertFalse(run.isReadyForVisit(null, 3));
    }

    @Test void pendingStorageClickKeepsOnlyItsOwnItemOutOfPausedReceipts() throws Exception {
        var blocked = run(stage(0, ORE, 8, RecipeStep.Kind.GT_MACHINE, Set.of()), 0);
        var other = run(stage(1, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of()), 0);
        var job = job(METAL, 8, blocked.stage, other.stage);
        var tasks = manager(job, 0, 8);
        set(tasks, "activeOrder", null);
        var fetch = mock(StorageFetchAction.class);
        when(fetch.hasPendingTransfer()).thenReturn(true);
        when(fetch.pendingKeys()).thenReturn(Set.of(ORE));
        set(job, "activeStep", fetch);
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, blocked, 1, other)));
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var ore = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 3);
        var metal = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 4);
        var clicks = com.gtnhrts.interaction.click.ClickReceipts.live();
        var observe = TaskManager.class.getDeclaredMethod("observePaused", Minecraft.class);
        observe.setAccessible(true);
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            keys.when(() -> ItemKeyAdapter.stackMatches(ore, ORE)).thenReturn(true);
            keys.when(() -> ItemKeyAdapter.stackMatches(metal, METAL)).thenReturn(true);
            clicks.beginOverlay(new Object(), new Object(), 17);
            job.pauseByUser(mc);
            mc.thePlayer.inventory.mainInventory[9] = ore;
            mc.thePlayer.inventory.mainInventory[10] = metal;
            observe.invoke(tasks, mc);
            observe.invoke(tasks, mc);
            assertTrue(clicks.unsettled());
            assertEquals(0, blocked.collectedOutput);
            assertEquals(4, other.playerSupply());
            verify(fetch, never()).tick(mc);
        } finally {
            clicks.reset();
        }
    }

    @Test void delayedPortReceiptAndForwardingDoNotHideTheNextBatch() {
        var run = run(stage(0, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of()), 0);
        var pause = new PausedReceipts();
        pause.begin(List.of(run), k -> 0);
        long now = System.currentTimeMillis();
        run.observeReading(new MachineReading.Sample(reading(now, 100, true), null, false), now);
        assertFalse(pause.observe(k -> 4, (r, key, n) -> fail()));
        run.collectedOutput += 4; // 稍后原机器确认取走的正是刚入包的 4 件。
        pause.forwarded(METAL, 4);
        assertFalse(pause.observe(k -> 0, (r, key, n) -> fail()));
        run.observeReading(null, now + 5000);
        assertTrue(pause.observe(k -> 4, (r, key, n) -> assertEquals(4, n)));
        assertEquals(8, run.collectedOutput);
        assertEquals(4, run.playerSupply());
    }

    @Test void confirmedLoadStillBelongsToTheMachineWhenItsSignalDisappears() {
        var stage = stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var run = new ActiveMachineRun(stage, 0);
        assertTrue(run.manualInput(new BlockPos3(3, 64, 0), ORE, 16, 16));
        var pause = new PausedReceipts();
        pause.begin(List.of(run), k -> 0);
        run.observeReading(null, System.currentTimeMillis());
        assertTrue(pause.observe(k -> 48, (r, key, n) -> assertEquals(48, n)));
        assertFalse(run.hasRemainingInputsToLoad());
        assertEquals(16, run.uncollectedFedOutput());
        assertFalse(pause.observe(k -> 64, (r, key, n) -> fail()));
        assertFalse(run.isComplete());
        assertEquals(48, run.playerSupply());
        run.collectedOutput += 16;
        assertFalse(pause.observe(k -> 64, (r, key, n) -> fail()));
        assertTrue(run.isComplete());
    }

    @Test void pendingFluidRequestFollowsOnlyTheUnfinishedWorkAndHudShowsTheLastSixteen() throws Exception {
        var water = ItemKey.fluid("water");
        var stage = stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var recipe = new RecipeStep("wash", RecipeStep.Kind.GT_MACHINE, "gt.recipe.chemicalreactor", 2, -1, 600,
                List.of(IngredientSpec.consumed(ORE, 1), IngredientSpec.consumed(water, 1000)), List.of(),
                false, METAL, 1, List.of());
        var station = WorldStation.gtMachine(stage.station.pos, recipe.machineId, "Reactor", 2, 0, -1);
        var wash = new PlannedStage(0, recipe, station, 64, 64, Map.of(ORE, 64, water, 64000), List.of(), Set.of());
        var job = job(METAL, 64, wash);
        var run = new ActiveMachineRun(wash, 0);
        assertTrue(run.manualInput(station.pos, ORE, 16, 16));
        assertTrue(run.manualInput(station.pos, water, 16000, 16000));
        run.awaitingBusSupply = true;
        run.missingCarriedInput = water;
        run.sharedFluidDemandMb.put("water", 576);
        run.sharedInputSupply = new ActiveMachineRun.SharedInputSupply(water, 64576);
        var bookings = new JobReservations(job.getPlan(), new boolean[1], Map.of(0, run));
        bookings.queueStock(Map.of(), Map.of(water, 144));
        bookings.reserveSiblingFluids(run);
        assertEquals(144, run.sharedInputSupply.missing(64000));
        bookings.reserveSiblingFluids(run);
        assertEquals(144, run.sharedInputSupply.missing(64000));
        run.creditPlayerSupply(24, 16);
        assertEquals(24000, run.remainingFluidsToLoad.get(water));
        assertTrue(run.waitingForInput());
        assertTrue(run.needsResupply());
        run.creditPlayerSupply(24, 16);
        assertFalse(run.needsResupply());
        assertFalse(run.awaitingBusSupply);
        assertNull(run.missingCarriedInput);
        assertEquals(16, run.uncollectedFedOutput());
        assertFalse(run.isComplete());
        set(job, "runningStages", Map.of(0, run));
        set(job, "userPaused", true);
        set(job, "pausedStage", 0);
        var visit = new ProductionHud.Visit(mock(StorageFetchAction.class), station, false, false, true,
                false, null, null, null, false);
        assertEquals(ProductionHud.pickup(run, false), job.hudAction(visit).text());
    }

    @Test void pausedOutsideSupplyDoesNotCancelAlreadyProcessingBatchesOrRequireUnsentInputs() {
        var run = run(stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of()), 0);
        run.remainingItemsToLoad.put(ORE, 48);
        var pause = new PausedReceipts();
        pause.begin(List.of(run), k -> 0);
        long now = System.currentTimeMillis();
        run.observeReading(new MachineReading.Sample(reading(now, 100, true), null, false), now);
        assertEquals(16, run.uncollectedFedOutput());
        assertTrue(pause.observe(k -> 64, (r, item, n) -> assertEquals(48, n)));
        assertEquals(48, run.playerSupply());
        assertFalse(run.hasRemainingInputsToLoad());
        assertFalse(run.isComplete());
        run.observeReading(null, now + 5000);
        assertFalse(pause.observe(k -> 64, (r, item, n) -> fail()));
        assertEquals(16, run.uncollectedFedOutput());
    }

    @Test void stalledExtractorResumesTheOriginalReceiptBeforeConsideringMoreInputs() throws Exception {
        var fluid = ItemKey.fluid("molten.rubber");
        var recipe = new RecipeStep("extract", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                2, -1, 100, List.of(IngredientSpec.consumed(ORE, 1)), List.of(), false, fluid, 144, List.of());
        var machine = new WorldStation(new BlockPos3(35, 130, 3), StationType.GT_SINGLEBLOCK,
                recipe.machineId, recipe.recipeId, 2, 0, -1);
        var stage = new PlannedStage(0, recipe, machine, 16, 2304, Map.of(ORE, 16), List.of(), Set.of());
        var job = job(fluid, 2304, stage);
        var run = run(stage, 864);
        run.emptyCollectVisits = 4;
        set(job, "state", ProductionJob.State.FAILED);
        set(job, "pendingMachineVisit", run);
        assertTrue(job.pauseForLoadedMachine(null));
        assertTrue(job.isUserPaused());
        assertFalse(job.canRefreshPausedPlan());
        job.resumeFromPause();
        assertEquals(List.of(run), job.getRunningRunsSnapshot());
        assertEquals(1440, run.expectedHarvest() - run.collectedOutput);
        assertFalse(run.hasRemainingInputsToLoad());
        assertEquals(0, run.emptyCollectVisits);
        assertFalse(job.pauseForLoadedMachine(null));
    }

    @Test void resumedCraftKeepsTheOriginalGoalAndCountsEachReceiptOnce() throws Exception {
        var part = stage(0, ORE, 12, RecipeStep.Kind.CRAFTING_3X3, Set.of());
        var product = stage(1, METAL, 26, RecipeStep.Kind.CRAFTING_3X3, Set.of(0));
        var job = job(METAL, 26, part, product);
        var tasks = manager(job, 6, 32);
        job.recordCraftReceipt(0, 12);
        job.markStageCompleted(0);
        assertEquals(1, job.getCompletedStageCount());
        assertEquals(6, tasks.productionHud().received());
        assertEquals(32, tasks.productionHud().goal());
        job.recordCraftReceipt(1, 4);
        job.recordCraftReceipt(1, 4);
        set(job, "userPaused", true);
        assertEquals(TaskReport.State.PAUSED, tasks.productionHud().state());
        assertEquals(10, tasks.productionHud().received());
        set(job, "userPaused", false);
        assertEquals(10, tasks.productionHud().received());
        job.recordCraftReceipt(1, 26);
        job.markStageCompleted(1);
        assertEquals(32, tasks.productionHud().received());
        assertEquals(0, manager(job(METAL, 32, stage(0, METAL, 32, RecipeStep.Kind.GT_MACHINE, Set.of())), 0, 32).productionHud().received());
    }

    @Test void inlineFluidAndParallelReceiptsExcludeOldOutputsAndStayCountedAfterSettlement() throws Exception {
        var acid = ItemKey.fluid("acid");
        var a = stage(0, acid, 100, RecipeStep.Kind.GT_MACHINE, Set.of());
        var b = stage(1, acid, 100, RecipeStep.Kind.GT_MACHINE, Set.of());
        var c = stage(2, acid, 100, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(acid, 300, a, b, c);
        var old = run(c, 83);
        old.checkingOldOutputs = true;
        var one = run(a, 100);
        var inline = run(b, 37);
        set(job, "runningStages", new java.util.LinkedHashMap<>(Map.of(0, one, 2, old)));
        var action = mock(MachineProcessAction.class);
        when(action.getRun()).thenReturn(inline);
        when(action.mayHaveInputsInMachine()).thenReturn(true);
        set(job, "activeStep", action);
        var hud = job.hud(0, 300, 1000);
        assertTrue(hud.fluid());
        assertEquals(137, hud.received());
        job.markStageCompleted(0);
        assertEquals(137, job.hud(0, 300, 1300).received());
        assertEquals(37, inline.collectedOutput);
    }

    @Test void recoverableWaitAndUnresolvedTransferUseDifferentCardsAndPreserveDetails() throws Exception {
        var stage = stage(0, METAL, 32, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 32, stage);
        var run = run(stage, 6);
        run.waitingForCellsVisits = 1;
        run.outputBlockedByInventory = true;
        set(job, "runningStages", Map.of(0, run));
        var tasks = manager(job, 0, 32);
        try (var managers = mockStatic(TaskManager.class)) {
            managers.when(TaskManager::get).thenReturn(tasks);
            var waiting = MuoniumIslandBridge.captureLiveRtsSummary();
            assertFalse(waiting.report.alert());
            assertEquals(6.0 / 32, waiting.progress);
            assertEquals(waiting.title, MuoniumIslandBridge.buildLiveRtsSummary()[0]);
            var step = mock(MachineProcessAction.class);
            when(step.getRun()).thenReturn(run);
            when(step.getStation()).thenReturn(stage.station);
            set(job, "activeStep", step);
            job.holdForReview(null, "unsettled transfer @ 44,33,22");
            var held = MuoniumIslandBridge.captureLiveRtsSummary();
            assertTrue(held.report.stopped());
            assertEquals(waiting.progress, held.progress);
            assertEquals(stage.station.displayName, tasks.productionHud().machine());
            assertFalse(tasks.productionHud().action().isBlank());
            assertFalse(held.sub.contains("44,33,22"));
            assertTrue(job.taskReport().reason().contains("44,33,22"));
            assertNull(tasks.productionHud().controller());
        }
    }

    @Test void sharedControllersUseTheSlowestCoveredBatchAndOnlyHighlightAWorkingMember() throws Exception {
        var a = stage(0, METAL, 4, RecipeStep.Kind.GT_MACHINE, Set.of());
        var b = stage(1, METAL, 4, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 4, a);
        var run = run(a, 0);
        run.parallel = new MultiblockBatch(a, List.of(a.station, b.station));
        set(job, "runningStages", Map.of(0, run));
        long now = 12000;
        run.observeReading(null, now - 500);
        var observations = mock(WorkshopObservations.class);
        var fast = new MachineReading.Sample(reading(now, 400, true), reading(now - 500, 300, true), false);
        var slow = new MachineReading.Sample(reading(now, 200, true), reading(now - 500, 100, true), false);
        try (var provider = mockStatic(WorkshopObservations.class)) {
            provider.when(WorkshopObservations::get).thenReturn(observations);
            when(observations.sample(a.station)).thenReturn(fast).thenReturn(null);
            when(observations.sample(b.station)).thenReturn(slow);
            var both = job.hud(0, 4, now);
            assertEquals(a.station.pos, both.controller());
            assertEquals(20, both.batchTicks());
            assertEquals(40, both.orderTicks());
            assertEquals(2, both.batch());
            assertSame(both, job.hud(0, 4, now + 50));
            var one = job.hud(0, 4, now + 300);
            assertEquals(b.station.pos, one.controller());
            assertEquals(0, one.received());
            when(observations.sample(a.station)).thenReturn(fast);
            var expiredEta = job.hud(0, 4, now + 1100);
            assertEquals(b.station.pos, expiredEta.controller());
            assertEquals(18, expiredEta.batchTicks());
            verify(observations, never()).watch(any());
        }
    }

    @Test void yieldingClearsTheVisitUntilTheWindowClosesButNeverHidesAPauseOrLiveBatch() throws Exception {
        var stage = stage(0, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 8, stage);
        var tasks = manager(job, 2, 10);
        var run = run(stage, 0);
        var step = mock(MachineProcessAction.class);
        when(step.getRun()).thenReturn(run);
        set(job, "activeStep", step);
        set(job, "activeStepIsLoad", true);
        try (var managers = mockStatic(TaskManager.class)) {
            managers.when(TaskManager::get).thenReturn(tasks);
            for (String lang : List.of("zh_CN", "en_US")) {
                RtsI18n.setLanguageOverrideForTest(lang);
                assertEquals(stage.station.pos, tasks.productionHud().controller());
                set(tasks, "waitingForPlayer", true);
                var summary = MuoniumIslandBridge.captureLiveRtsSummary();
                assertEquals(zhEn("关窗后自动继续", "Close window to resume"), summary.sub);
                assertEquals(.2, summary.progress);
                assertFalse(summary.report.alert());
                assertNull(tasks.productionHud().controller());
                set(job, "userPaused", true);
                assertEquals(TaskReport.State.PAUSED, tasks.productionHud().state());
                set(job, "userPaused", false);
                set(tasks, "waitingForPlayer", false);
                assertEquals(zhEn("正在投料", "Loading materials"), tasks.productionHud().action());
                assertEquals(stage.station.pos, tasks.productionHud().controller());
            }
            long now = System.currentTimeMillis();
            run.observeReading(null, now - 500);
            run.observeReading(new MachineReading.Sample(reading(now, 200, true),
                    reading(now - 500, 100, true), false), now);
            set(job, "runningStages", Map.of(0, run));
            set(tasks, "waitingForPlayer", true);
            assertEquals(2, tasks.productionHud().batch());
            assertEquals(stage.station.pos, tasks.productionHud().controller());
            set(tasks, "activeJob", null);
            set(tasks, "pendingResumeSnapshot", new JobRecoveryManager.RecoverySnapshot(METAL, 10, 0, false,
                    List.of(), 1).receivedTarget(2));
            assertEquals("Close window to resume", MuoniumIslandBridge.captureLiveRtsSummary().sub);
            set(tasks, "waitingForPlayer", false);
            assertEquals("Preparing materials", tasks.productionHud().action());
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    @Test void unreadBusStockNamesTheInputWithoutClaimingAShortage() throws Exception {
        var stage = stage(0, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 8, stage);
        var run = new ActiveMachineRun(stage, 0);
        run.missingCarriedInput = ORE;
        var tasks = manager(job, 0, 8);
        set(job, "userPaused", true);
        set(tasks, "waitingForPlayer", true);
        set(job, "uncheckedSupply", Map.of(0, "No readable stock @(11, 22, 33)"));
        try (var managers = mockStatic(TaskManager.class)) {
            managers.when(TaskManager::get).thenReturn(tasks);
            for (String lang : List.of("zh_CN", "en_US")) {
                RtsI18n.setLanguageOverrideForTest(lang);
                job.recordBusProblem(run, Map.of());
                var summary = MuoniumIslandBridge.captureLiveRtsSummary();
                assertTrue(summary.report.stopped());
                assertTrue(summary.sub.contains(zhEn("请核对取料 ", "Check supply of ") + ORE.displayName), summary.sub);
                assertFalse(summary.sub.contains("@"));
                assertTrue(job.taskReport().reason().contains("No readable stock"));
            }
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    private static TaskReportMemory memory(TaskManager tasks) throws Exception {
        var field = TaskManager.class.getDeclaredField("stoppedReport");
        field.setAccessible(true);
        return (TaskReportMemory) field.get(tasks);
    }

    private static void checkStoppedCard(TaskManager tasks, String expected) {
        var summary = MuoniumIslandBridge.captureLiveRtsSummary();
        assertTrue(summary.report != null && summary.report.stopped(), summary.title + " " + summary.sub);
        assertEquals(expected, tasks.orderHud(tasks.taskReport()).action());
        assertTrue(summary.sub.endsWith(expected), summary.sub);
        assertFalse(summary.sub.contains("@") || summary.sub.contains("#") || summary.sub.contains("ModularContainer")
                || summary.sub.contains("remainingItems") || summary.sub.contains("→"), summary.sub);
    }

    @Test void retainedControllerReportsUseCurrentObservationsAndDoNotFollowTheNextOrder(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var stage = stage(0, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 8, stage);
        var tasks = manager(job, 0, 8);
        set(tasks, "activeJob", null);
        var memory = memory(tasks);
        var row = new ProductionQueue.QueueEntry(METAL, null, 8);
        var next = new ProductionQueue.QueueEntry(ORE, null, 3);
        var queue = mock(ProductionQueue.class);
        when(queue.findByEntryId(row.entryId)).thenReturn(row);
        when(queue.findByEntryId(next.entryId)).thenReturn(next);
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("access.properties").toFile());
        var machine = mock(MultiblockProcessAction.class);
        when(machine.getRun()).thenReturn(run(stage, 0));
        set(job, "activeStep", machine);
        try (var managers = mockStatic(TaskManager.class); var queues = mockStatic(ProductionQueue.class, CALLS_REAL_METHODS)) {
            managers.when(TaskManager::get).thenReturn(tasks);
            queues.when(ProductionQueue::get).thenReturn(queue);
            for (String lang : List.of("zh_CN", "en_US")) {
                RtsI18n.setLanguageOverrideForTest(lang);
                var furnace = new WorldStation(new BlockPos3(18, 65, 73), StationType.GT_MULTIBLOCK,
                        stage.recipe.machineId, zhEn("电力高炉 B", "Electric furnace B"), 2, 0, -1,
                        1800, false, List.of(), List.of(), List.of(), List.of(), List.of());
                when(machine.failedController()).thenReturn(furnace);
                String voltage = zhEn("配方电压不足，需 8192 V (IV T5)，识别到的加工等级 MV T2",
                        "Insufficient recipe voltage, requires 8192 V (IV T5). Detected processing tier MV T2");
                String change = zhEn("投料后 GT 检查结果有变化，请核对配方和输入 · ",
                        "GT check changed after loading. Check recipe and inputs · ");
                for (var pair : List.of(
                        List.of(zhEn("GT 报告结构未成型，请检查控制器结构页", "GT reports incomplete structure. Check controller structure"),
                                zhEn("未成型，请检查结构", "Check incomplete structure")),
                        List.of(change + voltage, zhEn("需 IV，当前 MV，请核对电压", "Need IV, now MV. Check tier")),
                        List.of(change + zhEn("配方功率不足，需 8192 EU/t，识别到的加工等级 MV T2",
                                        "Insufficient recipe power, requires 8192 EU/t. Detected processing tier MV T2"),
                                zhEn("功率不足，需 8192 EU/t", "Supply 8192 EU/t")),
                        List.of(zhEn("已检查输出，未见新产物，GT 显示（未确认属于本批）",
                                        "Output checked, no new product. GT display (batch unknown) ") + voltage,
                                zhEn("未见产物，请核对配方和进出料", "No output. Check recipe and I/O")),
                        List.of(zhEn("工作开关已关闭，请核对后开启，上次停机原因 ", "Switch off. Check and enable the machine. Last shutdown: ") + voltage,
                                zhEn("已关机，请核对开关", "Off. Check work switch")),
                        List.of(zhEn("机器原本已关闭，未更改工作开关", "Machine was already off, switch unchanged"),
                                zhEn("已关机，请核对开关", "Off. Check work switch")),
                        List.of(zhEn("重开窗口后仍未收到工作开关读数", "No switch reading after reopening"),
                                zhEn("开关未读，请核对原机", "Verify machine switch")),
                        List.of(zhEn("GT 报告维护故障，请检查维护仓", "GT reports maintenance faults. Check the maintenance hatch"),
                                zhEn("请检查维护仓", "Check maintenance hatch")),
                        List.of(zhEn("未识别控制器状态控件 ", "Unrecognized controller controls ") + "ModularContainer#90",
                                zhEn("控件未识别，请核对控制器", "Unknown controls. Check UI")),
                        List.of(zhEn("窗口已开，未收到成型或错误码读数 ", "Window open, no structure or error reading ") + "ModularContainer#91",
                                zhEn("未读到成型状态，请复查", "No structure data. Recheck")),
                        List.of("0/8 · " + zhEn("蒸汽排气口被挡，请清空排气面", "Steam vent blocked. Clear the exhaust side"),
                                zhEn("排气受阻，请清空排气面", "Clear blocked steam vent")),
                        List.of("0/8 · " + zhEn("输出仍堵塞，请检查导出方向和相邻容器", "Output still blocked. Check export side and destination"),
                                zhEn("输出堵塞，请清理出口", "Clear blocked output")))) {
                    String raw = "Steam · 蒸汽 · " + furnace.displayName + " @" + furnace.pos + " · " + pair.get(0)
                            + " remainingItemsToLoad={power=1}";
                    job.recordStepProblem(raw);
                    assertEquals(raw, job.taskReport().reason());
                    memory.remember(job.taskReport(), row.entryId, 0, job.stoppedMachine(), job.stoppedGuidance());
                    checkStoppedCard(tasks, pair.get(1));
                    assertEquals(furnace.displayName, tasks.orderHud(job.taskReport()).machine());
                }
                when(machine.failedController()).thenReturn(null);
                when(machine.diagnosedController()).thenReturn(furnace);
                job.recordStepProblem(zhEn("待补原料未到背包 铜粉，已投 2/8", "Missing top-up in inventory Copper dust, loaded 2/8")
                        + " @" + furnace.pos);
                memory.remember(job.taskReport(), row.entryId, 0, job.stoppedMachine(), job.stoppedGuidance());
                assertEquals(furnace.displayName, tasks.orderHud(job.taskReport()).machine());
                checkStoppedCard(tasks, zhEn("请核对取料 铜粉", "Check supply of Copper dust"));
                for (int required : List.of(5, 2)) {
                    var recipe = new RecipeStep("blast", RecipeStep.Kind.GT_MACHINE, stage.recipe.machineId, required,
                            -1, 2700, false, false, 600, List.of(), List.of(), false, ORE, 1, List.of());
                    var root = new RecipeTreeNode(ORE, 3, 0, 0, recipe, null, 3, false, true, "Missing furnace", List.of());
                    var plan = ProductionPlan.fail(ORE, 3, Map.of(), ProductionPlanner.collectLeafMissingRequirements(root), root, "");
                    var report = TaskReport.planning(ORE, 3, plan, "", true,
                            r -> StationDiagnostics.explain(r, List.of(furnace), access, furnace.pos));
                    memory.remember(report, next.entryId, 0, "", ProductionHud.guidance(plan, report));
                    assertNull(tasks.orderHud(job.taskReport()));
                    assertEquals("", tasks.orderHud(report).machine());
                    checkStoppedCard(tasks, required == 5 ? zhEn("需 IV，当前 MV，请核对电压", "Need IV, now MV. Check tier")
                            : zhEn("炉温需 2700 K，当前 1800 K", "Heat 2700 K, now 1800 K"));
                    next.setLastPlan(plan);
                }
                var root = new RecipeTreeNode(ORE, 3, 0, 0, stage.recipe, furnace, 3, false, true, "",
                        List.of(RecipeTreeNode.missingLeaf(METAL, 3, 3, false, "")));
                var unverified = ProductionPlan.fail(ORE, 3, Map.of(),
                        List.of(new ProductionPlan.MissingRequirement(METAL, 3, "")), root, "")
                        .awaitingStock("Storage not verified at " + furnace.pos);
                var report = TaskReport.planning(ORE, 3, unverified, unverified.summary, true, r -> fail());
                memory.remember(report, next.entryId, 0, "", ProductionHud.guidance(unverified, report));
                checkStoppedCard(tasks, zhEn("请核实库存和取料权限", "Verify stock and access"));
            }
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    private static MachineReading sample(long now, int progress, int total, List<MachineReading.Content> expected) {
        return new MachineReading(MachineReading.Source.WAILA, now,
                new MachineReading.Work(true, null, progress, total, false, false, false),
                new MachineReading.Power(null, null, null), new MachineReading.Structure(false, false, 64, 100f),
                List.of(new MachineReading.Content(ORE, 62, null)),
                List.of(new MachineReading.Content(METAL, 999, null)), expected);
    }

    private static PlannedStage plates() {
        var recipe = new RecipeStep("plates", RecipeStep.Kind.GT_MACHINE, "bender", 2, 1, 24,
                List.of(IngredientSpec.circuit(1), IngredientSpec.consumed(ORE, 1)), List.of(), false, METAL, 2, List.of());
        var station = new WorldStation(new BlockPos3(0, 64, 0), StationType.GT_SINGLEBLOCK, "bender", "Bender", 2, 0, -1);
        return new PlannedStage(0, recipe, station, 10, 20, Map.of(ORE, 10), List.of());
    }

    @Test void manualGtWindowPairsBothEndsAndPersistsOnlyActualReceipts() throws Exception {
        var gas = ItemKey.fluid("chlorine");
        var recipe = new RecipeStep("chlorination", RecipeStep.Kind.GT_MACHINE, "bender", 2, 1, 24,
                List.of(IngredientSpec.consumed(ORE, 1), IngredientSpec.consumed(gas, 400)),
                List.of(), false, METAL, 2, List.of());
        var stage = new PlannedStage(0, recipe, plates().station, 10, 20, Map.of(ORE, 10, gas, 4000), List.of());
        var job = job(METAL, 20, stage);
        var run = new ActiveMachineRun(stage, 0);
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, run)));
        set(job, "userPaused", true);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var gui = mock(com.cleanroommc.modularui.screen.ModularContainer.class);
        var data = mock(com.cleanroommc.modularui.factory.PosGuiData.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class, withSettings()
                .extraInterfaces(gregtech.api.interfaces.tileentity.IGregTechTileEntity.class)
                .defaultAnswer(call -> call.getMethod().getName().equals("getMetaTileID")
                        ? stage.station.metaTileId : RETURNS_DEFAULTS.answer(call)));
        tile.yCoord = 64;
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(tile);
        when(data.getTileEntity()).thenReturn(tile);
        when(gui.getGuiData()).thenReturn(data);
        mc.thePlayer.openContainer = gui;
        var slots = ContainerSlotAdapter.inspect(null, null, null);
        var machine = new net.minecraft.inventory.InventoryBasic("GT", false, 2);
        slots.machineInputSlots.add(new net.minecraft.inventory.Slot(machine, 0, 0, 0));
        slots.machineOutputSlots.add(new net.minecraft.inventory.Slot(machine, 1, 0, 0));
        var ore = new net.minecraft.item.Item() {};
        var plate = new net.minecraft.item.Item() {};
        var rules = mock(StorageAccessConfig.class);
        when(rules.canOperateDirectly(stage.station)).thenReturn(true);
        try (var access = mockStatic(StorageAccessConfig.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var fluids = mockStatic(com.gtnhrts.production.execution.gui.FluidGuiHelper.class);
             var adapter = mockStatic(ContainerSlotAdapter.class);
             var keys = mockStatic(ItemKeyAdapter.class)) {
            windows.when(() -> HeadlessContainerHelper.isPlayerOwnedWindow(mc)).thenReturn(true);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            adapter.when(() -> ContainerSlotAdapter.inspect(gui, stage.station, tile)).thenReturn(slots);
            keys.when(() -> ItemKeyAdapter.stackMatches(any(), any())).thenAnswer(c -> {
                net.minecraft.item.ItemStack stack = c.getArgument(0);
                return stack != null && (stack.getItem() == ore ? ORE : METAL).equals(c.getArgument(1));
            });
            var tank = mock(com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler.class);
            when(tank.canFillSlot()).thenReturn(true);
            var level = new java.util.concurrent.atomic.AtomicInteger();
            fluids.when(() -> FluidGuiHelper.findFluidHandlers(gui)).thenReturn(List.of(tank));
            fluids.when(() -> FluidGuiHelper.getFluidAmountInTank(tank, "chlorine")).thenAnswer(c -> level.get());
            fluids.when(() -> FluidGuiHelper.countFluidInPlayerInventory(mc, "chlorine")).thenAnswer(c -> 4000 - level.get());
            var bag = mc.thePlayer.inventory.mainInventory;
            bag[9] = new net.minecraft.item.ItemStack(ore, 10);
            bag[10] = new net.minecraft.item.ItemStack(plate, 12); // Old stock.
            machine.setInventorySlotContents(1, new net.minecraft.item.ItemStack(plate, 2));
            assertFalse(job.observeManualOutput(mc));
            bag[9].stackSize = 6;
            assertFalse(job.observeManualOutput(mc));
            machine.setInventorySlotContents(0, new net.minecraft.item.ItemStack(ore, 4));
            assertTrue(job.observeManualOutput(mc));
            assertEquals(6, run.remainingItemsToLoad.get(ORE));
            assertFalse(job.observeManualOutput(mc));
            bag[9] = null;
            machine.getStackInSlot(0).stackSize = 10;
            level.set(1500);
            assertTrue(job.observeManualOutput(mc));
            assertFalse(job.observeManualOutput(mc));
            assertEquals(2500, run.remainingFluidsToLoad.get(gas));
            assertEquals(1500, run.getPouredInputFluidMb("chlorine"));
            level.set(4000);
            assertTrue(job.observeManualOutput(mc));
            assertTrue(run.loadedOnce);
            assertFalse(run.creditInitialSolids(Map.of(ORE, 10)));
            assertFalse(job.observeManualOutput(mc));
            machine.setInventorySlotContents(1, null);
            bag[10].stackSize += 2;
            assertFalse(job.observeManualOutput(mc), "stock from before loading is not a receipt");
            assertEquals(0, run.collectedOutput);
            bag[10].stackSize = 12;
            machine.setInventorySlotContents(1, new net.minecraft.item.ItemStack(plate, 20));
            assertFalse(job.observeManualOutput(mc));
            bag[11] = bag[10];
            bag[10] = null;
            assertFalse(job.observeManualOutput(mc));
            machine.getStackInSlot(1).stackSize = 10;
            bag[11].stackSize = 22;
            assertTrue(job.observeManualOutput(mc));
            assertFalse(job.observeManualOutput(mc));
            assertEquals(10, job.hud(0, 20, 1000).received());
            machine.setInventorySlotContents(1, null);
            bag[11].stackSize = 32;
            assertTrue(job.observeManualOutput(mc));
            bag[11].stackSize = 12; // Already used downstream.
            assertFalse(job.observeManualOutput(mc));
            assertTrue(job.hasManualCompletion());
            assertEquals(20, job.hud(0, 20, 1250).received());
            var saved = new JobRecoveryManager.RecoverySnapshot(METAL, 20, 12, false, List.of(), 1)
                    .checkpointJob(mc, false, job);
            assertEquals(20, saved.confirmedOutput);
            assertTrue(saved.inFlightMachines.isEmpty());
            job.resumeFromPause();
            set(job, "jobTick", 20L);
            job.tick(mc);
            assertTrue(job.isStageCompleted(0));
            assertTrue(job.getRunningRunsSnapshot().isEmpty());
            assertEquals(20, job.hud(0, 20, 1600).received());
            verify(gui, never()).slotClick(anyInt(), anyInt(), anyInt(), any());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void playerCanFinishAStageOutsideAnyWindowAndResumeFromTheNewReceipt(boolean review) throws Exception {
        var stage = stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 64, stage);
        var run = run(stage, 30);
        run.remainingItemsToLoad.put(ORE, 10);
        run.missingCarriedInput = ORE;
        set(job, "movementOrder", new ItemMovements.Order("paused-bag-" + review, METAL));
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, run)));
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var item = new net.minecraft.item.Item();
        var bag = mc.thePlayer.inventory.mainInventory;
        bag[9] = new net.minecraft.item.ItemStack(item, 30);
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            keys.when(() -> ItemKeyAdapter.stackMatches(any(), eq(METAL))).thenAnswer(c ->
                    c.<net.minecraft.item.ItemStack>getArgument(0).getItem() == item);
            if (review) job.holdForReview(mc, "服务器纠正了另一笔操作");
            else job.pauseByUser(mc);
            bag[16] = bag[9];
            bag[9] = null;
            assertFalse(job.observeManualOutput(mc));
            bag[16].stackSize = 64;
            assertTrue(job.observeManualOutput(mc));
            assertFalse(job.observeManualOutput(mc));
            assertEquals(64, job.hud(0, 64, 1000).received());
            var rows = ItemMovements.rows("paused-bag-" + review, "");
            assertEquals(1, rows.size());
            assertEquals(34, rows.get(0).amount());
            assertEquals(ItemMovements.Action.SUPPLY, rows.get(0).action());
            assertEquals(34, run.playerSupply());
            assertEquals(0, rows.get(0).stage());
            assertTrue(job.hasManualCompletion());
            assertFalse(run.hasRemainingInputsToLoad());
            assertTrue(job.isUserPaused());
            job.resumeFromPause();
            set(job, "jobTick", 20L);
            job.tick(mc);
            assertTrue(job.isStageCompleted(0));
            assertTrue(job.getRunningRunsSnapshot().isEmpty());
            assertEquals(64, job.hud(0, 64, 1500).received());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void suppliedIntermediateDuringFetchIsReplannedOnlyWhileStillInTheBag(boolean review) throws Exception {
        var hot = ItemKey.of("test:hot_titanium");
        var job = job(METAL, 64, stage(0, hot, 64, RecipeStep.Kind.GT_MACHINE, Set.of()),
                stage(1, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of(0)));
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var fetch = mock(StorageFetchAction.class);
        when(fetch.getRequestingStage()).thenReturn(0);
        set(job, "activeStep", fetch);
        var held = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 20);
        mc.thePlayer.inventory.mainInventory[9] = held;
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            keys.when(() -> ItemKeyAdapter.stackMatches(held, hot)).thenReturn(true);
            if (review) job.holdForReview(mc, "服务器纠正了另一笔操作");
            else job.pauseByUser(mc);
            assertNull(job.suppliedIntermediate(mc));
            held.stackSize = 50;
            assertEquals(hot, job.suppliedIntermediate(mc));
            assertTrue(job.getRunningRunsSnapshot().isEmpty());
            held.stackSize = 20;
            assertNull(job.suppliedIntermediate(mc));
            verify(fetch, never()).tick(mc);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 24, 64})
    void parallelResumeUsesOnlyExtraHotIngotsStillCarriedAndLeavesOtherRunAlone(int provided) throws Exception {
        var hot = ItemKey.of("test:hot_titanium");
        var gas = ItemKey.of("test:titanium_chloride");
        var independent = stage(0, ItemKey.of("test:copper"), 8, RecipeStep.Kind.GT_MACHINE, Set.of());
        var upstream = stage(1, gas, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var blast = stage(2, hot, 64, RecipeStep.Kind.GT_MACHINE, Set.of(1));
        var freezer = stage(3, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of(2));
        var job = job(METAL, 64, independent, upstream,
                new PlannedStage(2, blast.recipe, blast.station, 64, 64, Map.of(gas, 64), List.of(), Set.of(1)),
                new PlannedStage(3, freezer.recipe, freezer.station, 64, 64, Map.of(hot, 64), List.of(), Set.of(2)));
        var copper = run(independent, 3);
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, copper)));
        var fetch = mock(StorageFetchAction.class);
        when(fetch.getRequestingStage()).thenReturn(1);
        set(job, "activeStep", fetch);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var held = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 1);
        mc.thePlayer.inventory.mainInventory[9] = held;
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            keys.when(() -> ItemKeyAdapter.stackMatches(held, hot)).thenReturn(true);
            job.pauseByUser(mc);
            held.stackSize += provided;
            job.resumeFromPause(mc);
            assertSame(copper, job.getRunningRunsSnapshot().get(0));
            assertEquals(3, copper.collectedOutput);
            var remaining = job.getPlan().stages.stream().filter(s -> !job.isStageCompleted(s.stageIndex)).toList();
            assertEquals(64, remaining.stream().mapToInt(s -> s.consumedInputs.getOrDefault(hot, 0)).sum());
            assertEquals(64 - provided, remaining.stream().mapToInt(s -> s.consumedInputs.getOrDefault(gas, 0)).sum());
            assertEquals(64 - provided, remaining.stream().filter(s -> s.recipe.primaryOutput.equals(gas))
                    .mapToInt(s -> s.expectedOutputCount).sum());
            assertEquals(64 - provided, remaining.stream().filter(s -> s.recipe.primaryOutput.equals(hot))
                    .mapToInt(s -> s.expectedOutputCount).sum());
            assertEquals(provided, job.extraReceipts().getOrDefault(hot, 0));
            job.pauseByUser(mc);
            job.resumeFromPause(mc);
            assertEquals(provided, job.extraReceipts().getOrDefault(hot, 0));
            assertFalse(job.producedStage(1));
        }
    }

    @Test void exitingBeforeResumeKeepsOnlyThePlayersNewIntermediates(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var hot = ItemKey.of("test:hot_titanium");
        var blast = stage(0, hot, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var freezer = stage(1, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of(0));
        var job = job(METAL, 64, blast, new PlannedStage(1, freezer.recipe, freezer.station, 64, 64,
                Map.of(hot, 64), List.of(), Set.of(0)));
        var tracked = new OrderIntermediates(Map.of(hot, new OrderIntermediates.Balance(3, 0)));
        var order = new JobRecoveryManager.RecoverySnapshot(METAL, 64, 0, true, List.of(), 1)
                .withIntermediates(tracked).bind("titanium");
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var held = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(), 3);
        mc.thePlayer.inventory.mainInventory[9] = held;
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            keys.when(() -> ItemKeyAdapter.stackMatches(held, hot)).thenReturn(true);
            job.pauseByUser(mc);
            held.stackSize += 24;
            assertTrue(job.observePausedSupply(mc, tracked));
            assertFalse(job.observePausedSupply(mc, tracked));
            var file = dir.resolve("paused.properties").toFile();
            JobRecoveryManager.writeSnapshot(file, order.checkpointJob(mc, true, job));
            var saved = JobRecoveryManager.readSnapshot(file);
            assertNotNull(saved);
            assertEquals(0, saved.confirmedOutput);
            assertEquals(Map.of(hot, 24), saved.intermediates.available(k -> 27));
            assertEquals(Map.of(hot, 5), saved.intermediates.available(k -> 8));
            assertTrue(saved.intermediates.available(k -> 3).isEmpty());
            held.stackSize -= 12;
            assertTrue(job.observePausedSupply(mc, tracked));
            job.resumeFromPause(mc);
            assertEquals(Map.of(hot, 12), job.extraReceipts());
        }
    }

    @Test void pausedFetchUsesTheLatestBagAndDoesNotTickTheOldVisit() throws Exception {
        var stage = stage(0, METAL, 192, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 192, stage);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var fetch = mock(StorageFetchAction.class);
        when(fetch.getRequestingStage()).thenReturn(0);
        set(job, "activeStep", fetch);
        var reservations = mock(JobReservations.class);
        set(job, "reservations", reservations);
        when(reservations.afterEarlierOrders(any())).thenAnswer(c -> c.getArgument(0));
        try (var game = mockStatic(Minecraft.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            job.pauseByUser(mc);
            long now = 1000;
            for (int n : new int[]{64, 164, 192, 176}) {
                when(reservations.playerStockForStage(mc, stage)).thenReturn(Map.of(ORE, n));
                job.tick(mc);
                var hud = job.hud(0, 192, now += 300);
                assertEquals(TaskReport.State.PAUSED, hud.state());
                assertTrue(hud.action().contains(n == 192 ? zhEn("备料完成", "Ready to load") : n + "/192"), hud.action());
                if (n < 192) {
                    assertTrue(hud.action().endsWith(" " + (192 - n)));
                    assertEquals(ProductionHud.Phase.FETCH, hud.move().phase());
                    assertEquals(n, hud.move().done());
                    assertEquals(192, hud.move().goal());
                }
            }
            verify(fetch, never()).tick(mc);
            assertFalse(job.canRefreshPausedPlan());
            job.resumeFromPause();
            assertFalse(job.isUserPaused());
            when(reservations.playerStockForStage(mc, stage)).thenReturn(Map.of(ORE, 192));
            var prepare = ProductionJob.class.getDeclaredMethod("createStorageFetchIfNeeded", Minecraft.class, PlannedStage.class);
            prepare.setAccessible(true);
            try (var stations = mockStatic(com.gtnhrts.world.StationRegistry.class);
                 var inspector = mockStatic(com.gtnhrts.world.GtMachineInspector.class)) {
                var registry = mock(com.gtnhrts.world.StationRegistry.class);
                stations.when(com.gtnhrts.world.StationRegistry::get).thenReturn(registry);
                assertNull(prepare.invoke(job, mc, stage));
                verify(registry, never()).getFetchSnapshot(any());
                verify(fetch).cancel(mc);
                verify(fetch, never()).tick(mc);
            }
        }
    }

    @Test void nearbyLightStartsTimerWithoutAHitAndUnloadedChunkDoesNotCancelIt() throws Exception {
        var stage = stage(0, METAL, 8, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 8, stage);
        var run = run(stage, 0);
        set(job, "runningStages", Map.of(0, run));
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(tile);
        when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(true);
        try (var game = mockStatic(Minecraft.class); var gt = mockStatic(com.gtnhrts.world.GtMachineInspector.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            gt.when(() -> com.gtnhrts.world.GtMachineInspector.observedActivity(tile, 0)).thenReturn(true);
            assertTrue(job.hud(0, 8, 1000).work().estimated());
            assertEquals(600, job.hud(0, 8, 1600).work().elapsedMs());
            run.observeActivity(1, 1);
            when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(false);
            run.observeActivity(0, 2);
            assertEquals(2250, job.hud(0, 8, 3250).work().elapsedMs());
            job.pauseByUser(null);
            assertEquals(4250, job.hud(0, 8, 5250).work().elapsedMs());
            assertEquals(0, run.collectedOutput);
            when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(true);
            gt.when(() -> com.gtnhrts.world.GtMachineInspector.observedActivity(tile, 0)).thenReturn(false);
            assertNull(job.hud(0, 8, 5600).work());
        }
    }

    @Test void pausedLocalStartCanOnlyProjectOneFedWaveAndNeverRestartsFromFrozenJobTicks() throws Exception {
        var stage = plates();
        var job = job(METAL, 20, stage);
        var run = new ActiveMachineRun(stage, 0);
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, run)));
        job.pauseByUser(null);
        assertTrue(run.manualInput(stage.station.pos, ORE, 1, 1));
        long now = run.hudSince() + 50;
        run.observeActivity(1, 0);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(tile);
        when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(true);
        try (var game = mockStatic(Minecraft.class); var gt = mockStatic(com.gtnhrts.world.GtMachineInspector.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            gt.when(() -> com.gtnhrts.world.GtMachineInspector.observedActivity(tile, stage.station.metaTileId))
                    .thenReturn(true);
            job.observePausedMachines(now);
            var running = job.hud(0, 20, now + 600);
            assertTrue(running.work().estimated());
            assertEquals(600, running.work().elapsedMs());
            assertEquals(228, running.orderTicks());
            assertNull(job.hud(0, 20, now + 1300).work());
            when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(false);
            assertNull(job.hud(0, 20, now + 3600).work());
            assertEquals(0, run.collectedOutput);
        }
    }

    @Test void firstManualWaveAfterPauseKeepsReadingAndStopsOnLocalOff() throws Exception {
        var stage = plates();
        var job = job(METAL, 20, stage);
        var run = new ActiveMachineRun(stage, 0);
        set(job, "runningStages", new java.util.HashMap<>(Map.of(0, run)));
        job.pauseByUser(null);
        assertTrue(run.manualInput(stage.station.pos, ORE, 3, 3));
        assertFalse(run.loadedOnce);
        long now = run.hudSince() + 300;
        var product = List.of(new MachineReading.Content(METAL, 2, null));
        var live = new MachineReading.Sample(sample(now, 12, 24, product), sample(now - 250, 7, 24, product), false);
        var observations = mock(WorkshopObservations.class);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(tile);
        when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(true);
        try (var provider = mockStatic(WorkshopObservations.class); var game = mockStatic(Minecraft.class);
             var gt = mockStatic(com.gtnhrts.world.GtMachineInspector.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            provider.when(WorkshopObservations::get).thenReturn(observations);
            gt.when(() -> com.gtnhrts.world.GtMachineInspector.observedActivity(tile, stage.station.metaTileId)).thenReturn(null);
            when(observations.sample(stage.station)).thenReturn(live);
            job.observePausedMachines(now);
            assertEquals(600, job.hud(0, 20, now).work().elapsedMs());
            when(observations.sample(stage.station)).thenReturn(null);
            var away = job.hud(0, 20, now + 350);
            assertTrue(away.work().estimated());
            assertEquals(950, away.work().elapsedMs());
            run.observeActivity(1, 0);
            gt.when(() -> com.gtnhrts.world.GtMachineInspector.observedActivity(tile, stage.station.metaTileId)).thenReturn(false);
            job.observePausedMachines(now + 700);
            run.collectedOutput = 2;
            var idle = job.hud(0, 20, now + 700);
            assertNull(idle.work());
            assertTrue(idle.action().contains(TaskReport.amount(METAL, 4)), idle.action());
            assertEquals(2, idle.received());
            assertEquals(stage.station.displayName, idle.machine());
            assertNull(run.lastSample());
            assertEquals(0, run.observedSince());
            verify(observations, times(2)).watch(stage.station);
            assertFalse(job.started());
        }
    }

    @Test void pausedDisplayCrossesOnlyFedCyclesWithoutGivingTheOrderReceipts() throws Exception {
        var stage = plates();
        var run = run(stage, 0);
        run.remainingItemsToLoad.put(ORE, 7); // Three of ten cycles actually fed.
        var job = job(METAL, 20, stage);
        set(job, "runningStages", Map.of(0, run));
        set(job, "userPaused", true);
        var product = List.of(new MachineReading.Content(METAL, 2, null));
        run.observeReading(null, 1000);
        run.observeReading(new MachineReading.Sample(sample(1500, 12, 24, product),
                sample(1250, 7, 24, product), false), 1500);
        var initial = job.hud(0, 20, 1500);
        assertEquals(TaskReport.State.PAUSED, initial.state());
        assertEquals(62, initial.work().stock().items().get(0).amount());
        assertEquals(1, initial.work().recipeInputs().items().get(1).amount());
        var next = job.hud(0, 20, 3250);
        assertTrue(next.work().estimated());
        assertEquals(1150, next.work().elapsedMs());
        assertEquals(193, next.orderTicks()); // 1 tick this cycle, 1 fed and 7 unfed cycles.
        assertEquals(12000, next.work().totalMs());
        assertEquals(0, next.received());
        assertEquals(0, run.collectedOutput);
        var exhausted = job.hud(0, 20, 4750);
        assertNull(exhausted.work());
        assertEquals(stage.station.displayName, exhausted.machine());
        assertTrue(exhausted.action().contains(TaskReport.amount(METAL, 6)), exhausted.action());
        run.observeReading(new MachineReading.Sample(sample(4900, 4, 24, product), null, false), 4900);
        var actual = job.hud(0, 20, 4900).work();
        assertFalse(actual.estimated());
        assertEquals(200, actual.elapsedMs());
        assertTrue(job.isUserPaused());
    }

    @Test void singleReadingKeepsLiveStockSeparateFromTheConfiguredCircuit() throws Exception {
        var stage = plates();
        var job = job(METAL, 20, stage);
        var run = run(stage, 10);
        set(job, "runningStages", Map.of(0, run));
        run.observeActivity(1, 1);
        run.observeReading(null, 1000);
        var expected = List.of(new MachineReading.Content(METAL, 1, null), new MachineReading.Content(METAL, 1, null));
        var current = sample(1600, 12, 24, expected);
        run.observeReading(new MachineReading.Sample(current, null, false), 1600);
        var first = job.hud(0, 20, 1600);
        assertEquals(12, first.batchTicks());
        assertFalse(first.measured());
        assertEquals(600, first.work().elapsed(1700));
        assertEquals(1200, first.work().cycleMs());
        assertEquals(12000, first.work().totalMs());
        assertTrue(first.work().inputs().live());
        assertEquals(1, first.work().inputs().items().size());
        assertEquals(62, first.work().inputs().items().get(0).amount());
        assertEquals(2, first.work().inputs().displaySize());
        assertEquals(1, first.work().inputs().recipeCircuit().key().meta);
        assertEquals(1, first.work().inputs().recipeCircuit().amount());
        assertEquals(2, first.work().outputs().items().get(0).amount());
        assertEquals(1, first.work().outputs().items().size());
        assertEquals(10, first.received());
        assertEquals(600, first.work().elapsed(2300));
        for (int number : new int[]{1, 7}) {
            var circuit = ItemKey.of("gregtech:gt.integrated_circuit", number);
            var withCircuit = new MachineReading(current.source(), 1600, current.work(), current.power(), current.structure(),
                    List.of(current.inputs().get(0), new MachineReading.Content(circuit, 2, null)), List.of(), expected);
            var inputs = ProductionWork.capture(run, stage.station, withCircuit, false, 2, 0).inputs();
            assertNull(inputs.recipeCircuit());
            assertEquals(2, inputs.displaySize());
            assertEquals(circuit, inputs.items().get(1).key());
            assertEquals(2, inputs.items().get(1).amount());
        }
        var stale = job.hud(0, 20, 3200);
        assertFalse(stale.work().inputs().live());
        assertNull(stale.work().inputs().recipeCircuit());
        assertEquals(1, stale.work().inputs().items().get(0).amount());
        assertEquals(1, stale.work().inputs().items().get(0).key().meta);
        assertEquals(1, stale.work().inputs().items().get(1).amount());
        assertEquals(2, stale.work().outputs().items().get(0).amount());
        assertTrue(stale.work().estimated());
        assertEquals(1000, stale.work().elapsedMs());
        assertEquals(10, run.collectedOutput);
    }

    @Test void packetIntervalChangesEtaButOnlyGtTicksChangeRecipeSeconds() throws Exception {
        var stage = plates();
        var expected = List.of(new MachineReading.Content(METAL, 2, null));
        for (int interval : new int[]{300, 600, 900}) {
            var job = job(METAL, 20, stage);
            var run = run(stage, 0);
            set(job, "runningStages", Map.of(0, run));
            run.observeReading(null, 1000);
            run.observeReading(new MachineReading.Sample(sample(2000, 12, 24, expected),
                    sample(2000 - interval, 0, 24, expected), false), 2000);
            var hud = job.hud(0, 20, 2000);
            assertTrue(hud.measured());
            assertEquals(interval / 50, hud.batchTicks());
            assertEquals(600, hud.work().elapsed(2000));
            assertEquals(850, hud.work().elapsed(2250));
            assertEquals(1200, hud.work().cycleMs());
            assertEquals(12000, hud.work().totalMs());
            var later = job.hud(0, 20, 2350);
            assertEquals(950, later.work().elapsed(2350));
            assertEquals(12000, later.work().totalMs());
            assertTrue(later.work().inputs().live());
            if (interval == 300) assertEquals(-1, later.batchTicks());
            assertEquals(-1, later.work().elapsed(3501));

            run.observeReading(new MachineReading.Sample(sample(2500, 6, 12, expected),
                    sample(2000, 12, 24, expected), false), 2500);
            var shorter = job.hud(0, 20, 2500).work();
            assertEquals(300, shorter.elapsed(2500));
            assertEquals(600, shorter.cycleMs());
            assertEquals(6000, shorter.totalMs());
        }
    }

    @Test void resetKeepsNewSingleBlockReadingAndWaitsForAnotherAdvance() throws Exception {
        var stage = plates();
        var job = job(METAL, 20, stage);
        var run = run(stage, 0);
        set(job, "runningStages", Map.of(0, run));
        var expected = List.of(new MachineReading.Content(METAL, 4, null));
        var last = sample(1000, 22, 24, expected);
        var next = sample(1250, 3, 24, expected);
        run.observeReading(new MachineReading.Sample(last, null, false), 1000);
        assertEquals(1100, job.hud(0, 20, 1000).work().elapsed(1000));
        run.observeReading(new MachineReading.Sample(next, last, false), 1250);
        var reset = job.hud(0, 20, 1250);
        assertFalse(reset.measured());
        assertEquals(150, reset.work().elapsed(1350));
        assertEquals(1200, reset.work().cycleMs());
        assertEquals(6000, reset.work().totalMs()); // Two recipe executions per cycle.
        assertEquals(21 + 3 * 24, reset.orderTicks());
        var projected = job.hud(0, 20, 2850);
        assertEquals(6000, projected.work().totalMs());
        assertEquals(13 + 2 * 24, projected.orderTicks()); // One real reset plus one projected boundary.
        assertEquals(62, reset.work().inputs().items().get(0).amount());
        assertTrue(reset.work().outputs().live());
        assertEquals(4, reset.work().outputs().items().get(0).amount());
        run.observeReading(new MachineReading.Sample(sample(1450, 7, 24, expected), next, false), 1450);
        assertEquals(450, job.hud(0, 20, 1450).work().elapsed(1550));
        run.observeReading(new MachineReading.Sample(sample(1650, 11, 24, expected), next, true), 1650);
        assertNull(job.hud(0, 20, 1650).work());
    }

    @Test void samePacketDisplayClockDoesNotBecomeAnExecutionSampleOrAnimateAfterAStop() throws Exception {
        var stage = stage(0, METAL, 10, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 10, stage);
        var run = run(stage, 0);
        set(job, "runningStages", Map.of(0, run));
        run.observeActivity(1, 1);
        var zero = new MachineReading.Sample(sample(1000, 0, 0, List.of()), null, false);
        run.observeReading(zero, 1000);
        var clock = new MachineReading.Sample(sample(1000, 12, 24, List.of()), null, false);
        var observations = mock(WorkshopObservations.class);
        try (var provider = mockStatic(WorkshopObservations.class)) {
            provider.when(WorkshopObservations::get).thenReturn(observations);
            when(observations.hudClock(stage.station, zero)).thenReturn(clock);
            var work = job.hud(0, 10, 1000).work();
            assertEquals(600, work.elapsedMs());
            assertEquals(1200, work.cycleMs());
            assertEquals(12000, work.totalMs());
            assertNull(work.inputs().recipeCircuit());
            assertEquals(1, work.inputs().displaySize());
            assertSame(zero, run.lastSample());
            assertEquals(0, run.lastSample().current().work().total());
            var reset = new MachineReading.Sample(sample(1300, 3, 24, List.of()), clock.current(), false);
            when(observations.hudClock(stage.station, zero)).thenReturn(reset);
            var next = job.hud(0, 10, 1300).work();
            assertEquals(150, next.elapsed(1350));
            assertFalse(next.advancing());
            assertTrue(next.inputs().live());
            assertSame(zero, run.lastSample());
            run.observeActivity(0, 2);
            run.observeReading(null, 1350);
            assertNull(job.hud(0, 10, 1350).work());
            assertEquals(0, run.collectedOutput);
            verify(observations, never()).watch(any());
        }
    }

    @Test void lightsAndZeroClocksUseStageWorkEvenDuringFetchAndOnAProxy() throws Exception {
        var stage = stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 64, stage);
        var run = run(stage, 16);
        set(job, "runningStages", Map.of(0, run));
        set(job, "activeStep", mock(StorageFetchAction.class));
        var timing = new JobTiming(1);
        timing.observe(0, 1, stage.station, 100, 1, 16);
        set(job, "timing", timing);
        run.observeActivity(1, 1);
        run.observeReading(new MachineReading.Sample(sample(1000, 0, 0, List.of()), null, false), 1000);
        var zero = job.hud(0, 64, 1000);
        assertEquals(stage.station.pos, zero.controller());
        assertEquals(600, zero.batchTicks());
        assertTrue(zero.work().estimated());
        assertEquals(0, zero.work().elapsedMs());
        assertEquals(16, zero.work().received());
        assertEquals(300, zero.work().stageTicks());
        assertEquals(64 * 600 * 50, zero.work().totalMs());
        assertEquals(0, zero.batch());
        run.boundLine = com.gtnhrts.production.lines.ProductionLine.singleMachineProxy("io", "io", stage.station.pos,
                List.of(), List.of(), null);
        var proxy = job.hud(0, 64, 1300);
        assertEquals(stage.station.pos, proxy.controller());
        assertEquals(300, proxy.work().stageTicks());
        assertEquals(300, proxy.work().elapsedMs());
        assertEquals(16, run.collectedOutput);
        assertFalse(proxy.work().inputs().live());
        run.observeActivity(0, 2);
        assertNull(job.hud(0, 64, 1600).work());
        assertEquals(16, run.collectedOutput);
    }

    @Test void splitLoadUsesTheLitFurnaceAndDividesRecipeRoundsOnlyOnce() throws Exception {
        var stage = stage(0, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of());
        var job = job(METAL, 64, stage);
        var run = run(stage, 0);
        var b = stage(1, METAL, 64, RecipeStep.Kind.GT_MACHINE, Set.of()).station;
        run.parallel = new MultiblockBatch(stage, List.of(stage.station, b));
        run.loadedOnce = false;
        run.remainingItemsToLoad.put(ORE, 32);
        set(run, "litMember", b);
        set(job, "runningStages", Map.of(0, run));
        run.observeActivity(1, 1);
        var hud = job.hud(0, 64, 1000);
        assertEquals(b.pos, hud.controller());
        assertEquals(32 * 600 * 50, hud.work().totalMs());
        assertEquals(-1, hud.work().stageTicks());
        assertEquals(0, hud.received());
    }

    private static MachineReading reading(long at, int progress, boolean on) {
        return new MachineReading(MachineReading.Source.WAILA, at,
                new MachineReading.Work(on, on, progress, 600, false, false, false),
                new MachineReading.Power(null, null, null), new MachineReading.Structure(false, false, 64, 100f),
                List.of(), List.of(), List.of(new MachineReading.Content(METAL, 2, null)));
    }

    @Test void acceleratedBatchBeatsFetchAndCannotCompleteAnOrderOrOutliveItsController() throws Exception {
        var a = stage(0, METAL, 4, RecipeStep.Kind.GT_MACHINE, Set.of());
        var b = stage(1, METAL, 1, RecipeStep.Kind.GT_MACHINE, Set.of());
        var c = stage(2, METAL, 1, RecipeStep.Kind.GT_MACHINE, Set.of(0, 1));
        var job = job(METAL, 6, a, b, c);
        var run = run(a, 0);
        set(job, "runningStages", Map.of(0, run));
        set(job, "activeStep", mock(StorageFetchAction.class));
        set(job, "highlightedTarget", new BlockPos3(999, 64, 0));
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = mock(WorldClient.class);
        var tasks = manager(job, 0, 6);
        long now = System.currentTimeMillis();
        run.observeReading(null, now - 500);
        run.observeActivity(1, 1);
        run.observeReading(new MachineReading.Sample(reading(now, 200, true),
                reading(now - 500, 100, true), false), now);
        var hud = job.hud(0, 6, now);
        assertEquals(2, hud.batch());
        assertEquals(40, hud.batchTicks());
        assertEquals(1200, hud.orderTicks()); // max(40 + 60, 600) + dependent 600
        assertEquals(0, hud.received());
        var single = job(METAL, 4, a);
        set(single, "runningStages", Map.of(0, run));
        assertEquals(100, single.hud(0, 4, now).orderTicks());
        assertEquals(a.station.getTelemetryPos(), tasks.renderTarget(false, mc));
        assertEquals(hud.controller(), tasks.renderTarget(true, mc));
        var distant = job.hud(0, 6, now + 1600);
        assertTrue(distant.work().estimated());
        assertEquals(368, distant.batchTicks());
        run.observeReading(new MachineReading.Sample(reading(now, 1, true),
                reading(now - 500, 500, true), false), now);
        var next = job.hud(0, 6, now);
        assertFalse(next.measured());
        assertEquals(599, next.batchTicks());
        assertEquals(50, next.work().elapsed(now));
        run.observeReading(new MachineReading.Sample(reading(now, 10, false),
                reading(now - 500, 5, true), false), now);
        assertEquals(-1, job.hud(0, 6, now + 300).batchTicks());
        assertEquals(0, run.collectedOutput);
        set(tasks, "activeJob", null);
        assertNull(tasks.renderTarget(false, mc));
    }
}
