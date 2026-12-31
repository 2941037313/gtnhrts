package com.gtnhrts.production.execution;

import com.gtnhrts.FailureLog;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionRecorderClientTest {
    @Test void separatesDispatchFromReceiptsAndAttributesPausedHelpToTheRightStage() {
        var events = new ArrayList<ProductionRecorder.Event>();
        var recorder = new ProductionRecorder("order", events::add);
        var dust = ItemKey.of("gregtech:gt.metaitem.01", 2364);
        var ingot = ItemKey.of("test:ingot");
        var recipe = new RecipeStep("furnace", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace",
                2, 11, 1200, List.of(IngredientSpec.consumed(dust, 1)), List.of(), false, ingot, 1, List.of());
        var port = new BlockPos3(3, 64, -17);
        var stages = java.util.stream.IntStream.range(0, 4)
                .mapToObj(i -> new ProductionPlan.PlannedStage(i, recipe, null, 2, 2, Map.of(dust, 2), List.of()))
                .toList();
        var plan = ProductionPlan.ok(ingot, 8, stages, Map.of(dust, 8), Map.of(dust, 8), null);
        var run = new ActiveMachineRun(stages.get(3), 0);
        recorder.begin(null, plan, List.of(), 8, false, false);
        recorder.enter(null, 15);
        try {
            recorder.startAction("MultiblockProcessAction", 3, port, true, false, null);
            ProductionRecorder.transferStep("BUS_SENT", port, dust, "requested=2");
            assertTrue(recorder.archive().actions().stream().anyMatch(e -> e.kind().equals("BUS_SENT")
                    && e.stage() == 3 && e.data().toString().contains("requested=2")));
            assertTrue(recorder.archive().transfers().isEmpty());
            recorder.portTransfer(run, ItemMovements.Action.LOAD, port, dust, 2, 0, 11, 9, 7, false);
            recorder.portTransfer(run, ItemMovements.Action.RECEIVE, null, ingot, 2, -1, -1, null, null, true);
            var receipts = events.stream().filter(e -> e.file() == ProductionRecorder.File.TRANSFERS).toList();
            assertEquals(2, receipts.size());
            var data = (Map<?, ?>) receipts.get(0).data();
            assertEquals(List.of(3, 64, -17), data.get("pos"));
            assertEquals(9, data.get("bagBefore"));
            assertEquals(7, data.get("bagAfter"));
            assertEquals(11, data.get("bagSlot"));
            assertEquals(3, receipts.get(1).stage());
            assertEquals(0, receipts.get(1).action());
            assertTrue((boolean) ((Map<?, ?>) receipts.get(1).data()).get("manual"));
            assertFalse(((Map<?, ?>) receipts.get(1).data()).containsKey("pos"));
            assertFalse(run.busDiagnostic().contains("{"));
            try (var log = mockStatic(FailureLog.class)) {
                log.when(() -> FailureLog.event(anyString())).thenThrow(new IllegalStateException("offline"));
                ProductionRecorder.transferStep("BUS_MATCHED", port, dust, "confirmed=2");
                assertEquals(1, recorder.droppedEvents());
                assertEquals(2, recorder.archive().transfers().size());
            }
        } finally {
            recorder.leave();
        }
    }

    @Test void sameJobAndInventoryWithRecordingDisabledEnabledOrBroken() throws Exception {
        try (var registry = mockStatic(StationRegistry.class);
             var loader = mockStatic(Loader.class);
             var log = mockStatic(FailureLog.class, CALLS_REAL_METHODS)) {
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            var events = new ArrayList<ProductionRecorder.Event>();
            log.when(() -> FailureLog.production(any())).thenAnswer(call -> events.add(call.getArgument(0)));
            log.when(FailureLog::productionEnabled).thenReturn(false);
            execute();
            assertTrue(events.isEmpty());
            log.when(FailureLog::productionEnabled).thenReturn(true);
            execute();
            var kinds = events.stream().map(ProductionRecorder.Event::kind).toList();
            assertTrue(kinds.containsAll(List.of("OPEN", "PLAN", "INITIAL", "START", "SLOTS", "DONE", "STAGE_COMPLETED")));
            assertTrue(events.stream().allMatch(e -> e.dropped() == 0));
            var slots = events.get(kinds.indexOf("SLOTS"));
            assertEquals(1, slots.action());
            assertEquals(0, slots.stage());
            assertEquals(2, ((List<?>) slots.data()).size());
            log.when(() -> FailureLog.production(any())).thenThrow(new IllegalStateException("disk failure"));
            execute();
            assertFalse(ProductionRecorder.observing());
        }
    }

    @Test void liveDispatchRecordsMissingMaterialOnlyWhenTheWaitChanges() {
        try (var registry = mockStatic(StationRegistry.class);
             var loader = mockStatic(Loader.class);
             var log = mockStatic(FailureLog.class, CALLS_REAL_METHODS)) {
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            var events = new ArrayList<ProductionRecorder.Event>();
            log.when(FailureLog::productionEnabled).thenReturn(true);
            log.when(() -> FailureLog.production(any())).thenAnswer(call -> events.add(call.getArgument(0)));
            var mc = mock(Minecraft.class);
            mc.thePlayer = mock(EntityClientPlayerMP.class);
            mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
            mc.theWorld = mock(WorldClient.class);
            var job = job(mc);
            for (int tick = 0; tick < 5; ++tick) job.tick(mc);
            var waits = events.stream().filter(e -> e.kind().equals("WAIT_BEGIN")).toList();
            assertEquals(1, waits.size());
            assertTrue(waits.get(0).data().toString().contains("MISSING_INPUTS"));
            assertTrue(waits.get(0).data().toString().contains("minecraft:sand"));
            assertEquals(0, job.getCompletedStageCount());
            assertFalse(events.stream().anyMatch(e -> e.kind().equals("START")));
            assertTrue(events.stream().allMatch(e -> e.dropped() == 0));
        }
    }

    @Test void successfulTransfersFailTheJobAndArchiveTheLoopOnTheThirdRound() throws Exception {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = mock(WorldClient.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var cell = new ItemStack(new Item(), 1, 32407);
        var key = ItemKey.of("gregtech:gt.metaitem.01", 32407, "大型铝流体单元");
        var chest = new BlockPos3(90, 66, -183);
        var events = new ArrayList<ProductionRecorder.Event>();
        try (var registry = mockStatic(StationRegistry.class);
             var loader = mockStatic(Loader.class);
             var client = mockStatic(Minecraft.class);
             var items = mockStatic(com.gtnhrts.production.recipe.ItemKeyAdapter.class);
             var log = mockStatic(FailureLog.class, CALLS_REAL_METHODS)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            items.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(cell)).thenReturn(key);
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            log.when(FailureLog::productionEnabled).thenReturn(true);
            log.when(() -> FailureLog.production(any())).thenAnswer(call -> events.add(call.getArgument(0)));
            var job = job(mc);
            var start = ProductionJob.class.getDeclaredMethod("startStep", IExecutionStep.class, int.class,
                    boolean.class, boolean.class, BlockPos3.class);
            start.setAccessible(true);
            for (int i = 0; i < 6; i++) {
                boolean fetch = i % 2 == 0;
                IExecutionStep action;
                if (fetch) {
                    var take = mock(com.gtnhrts.production.execution.actions.StorageFetchAction.class);
                    when(take.getChestPos()).thenReturn(chest);
                    when(take.getTotalFetchedCount()).thenReturn(1);
                    action = take;
                } else {
                    var put = mock(com.gtnhrts.production.execution.actions.StorageDepositAction.class);
                    when(put.getChestPos()).thenReturn(chest);
                    when(put.getDepositedCount()).thenReturn(1);
                    when(put.getDepositContext()).thenReturn("");
                    action = put;
                }
                when(action.tick(mc)).thenAnswer(call -> {
                    bag.mainInventory[35] = fetch ? cell : null;
                    return IExecutionStep.Status.DONE;
                });
                assertEquals(ProductionJob.State.RUNNING, job.getState());
                start.invoke(job, action, -1, false, false, chest);
                job.tick(mc);
            }
            assertEquals(ProductionJob.State.FAILED, job.getState());
            assertTrue(job.getFailureReason().contains("大型铝流体单元"));
            assertTrue(events.stream().anyMatch(event -> event.kind().equals("FAILED")
                    && event.data().toString().contains("无进展循环")));
        }
    }

    private void execute() throws Exception {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = mock(WorldClient.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        bag.mainInventory[9] = new ItemStack(new Item(), 4);
        var job = job(mc);
        var action = mock(IExecutionStep.class);
        when(action.tick(mc)).thenAnswer(call -> {
            bag.setItemStack(bag.mainInventory[9].splitStack(1));
            return IExecutionStep.Status.DONE;
        });
        var start = ProductionJob.class.getDeclaredMethod("startStep", IExecutionStep.class, int.class,
                boolean.class, boolean.class, BlockPos3.class);
        start.setAccessible(true);
        start.invoke(job, action, 0, false, false, null);
        job.tick(mc);
        verify(action, times(1)).tick(mc);
        assertEquals(1, job.getCompletedStageCount());
        assertEquals(3, bag.mainInventory[9].stackSize);
        assertEquals(1, bag.getItemStack().stackSize);
    }

    private ProductionJob job(Minecraft mc) {
        var input = ItemKey.of("minecraft:sand");
        var target = ItemKey.of("minecraft:glass");
        var recipe = new RecipeStep("test", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                List.of(IngredientSpec.consumed(input, 1)), List.of(), false, target, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(input, 1), List.of());
        var job = new ProductionJob(ProductionPlan.ok(target, 1, List.of(stage), Map.of(), Map.of(), null));
        job.recordProduction(mc, "order", 1, List.of(), false, false);
        return job;
    }
}
