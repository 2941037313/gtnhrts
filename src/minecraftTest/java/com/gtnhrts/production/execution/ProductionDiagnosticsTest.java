package com.gtnhrts.production.execution;

import com.gtnhrts.FailureLog;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionDiagnosticsTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final BlockPos3 box = new BlockPos3(40, 65, 25);
    private final TileEntity tile = mock(TileEntity.class);
    private final StationRegistry stations = mock(StationRegistry.class);
    private final StorageAccessConfig rules = mock(StorageAccessConfig.class);
    private final ItemStack sample = new ItemStack(new Item());
    private final ItemKey input = ItemKeyAdapter.fromStack(sample);
    private final WorldStation machine = WorldStation.gtMachine(new BlockPos3(44, 66, 71),
            "gt.recipe.chemicalreactor", "进阶化学反应釜 II", 3, 0, -1);
    private final RecipeStep recipe = new RecipeStep("chemical", RecipeStep.Kind.GT_MACHINE, machine.machineId,
            1, -1, 20, List.of(IngredientSpec.consumed(input, 1)), List.of(), false, ItemKey.of("test:dust"), 1, List.of());
    private final ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(
            0, recipe, machine, 1, 1, Map.of(input, 1), List.of());
    private final ProductionPlan plan = ProductionPlan.ok(recipe.primaryOutput, 1, List.of(stage), Map.of(), Map.of(), null);

    @BeforeEach void world() {
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        when(mc.theWorld.getTileEntity(box.x, box.y, box.z)).thenReturn(tile);
    }

    @Test void floatingArrivalNeedsActualSlotHitAndSkippedDrawerReachesBusCard() throws Exception {
        var job = new ProductionJob(plan);
        var engine = mock(NavigationEngine.class);
        var stand = new BlockPos3(39, 66, 26);
        var fetch = new StorageFetchAction(box, Map.of(input, 1)).forStage(0);
        var failure = StorageDrawerBridge.TakeResult.NO_HAND;
        var slot = new FunctionalDrawer.Slot(0, sample, 1, 2048, false);
        try (var nav = mockStatic(NavigationEngine.class);
             var registry = mockStatic(StationRegistry.class);
             var config = mockStatic(StorageAccessConfig.class);
             var loader = mockStatic(Loader.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var drawers = mockStatic(FunctionalDrawer.class);
             var bridge = mockStatic(StorageDrawerBridge.class)) {
            nav.when(NavigationEngine::get).thenReturn(engine);
            registry.when(StationRegistry::get).thenReturn(stations);
            config.when(StorageAccessConfig::get).thenReturn(rules);
            when(rules.isStorageReadable(box, null, input)).thenReturn(true);
            when(stations.storageEvidence(box)).thenReturn(
                    new StationRegistry.StorageEvidence(StationRegistry.Confidence.UNKNOWN, "", 0L, false));
            when(stations.findHolderSide(eq(box), any(), any())).thenReturn(-1);
            bridge.when(() -> StorageDrawerBridge.isDrawerTile(tile)).thenReturn(true);
            drawers.when(() -> FunctionalDrawer.isDrawer(tile)).thenReturn(true);
            drawers.when(() -> FunctionalDrawer.read(tile))
                    .thenReturn(new FunctionalDrawer.View(List.of(slot), false, false, false));
            drawers.when(() -> FunctionalDrawer.standForTake(mc, box, tile, 0)).thenReturn(stand);
            when(engine.isActuallyFlying(mc)).thenReturn(true);
            when(engine.getState()).thenReturn(NavigationEngine.State.ARRIVED);
            mc.thePlayer.posY = 69;
            assertEquals(RUNNING, fetch.tick(mc));
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine, times(2)).approach(eq(Goals.block(stand)), anyBoolean(), anyBoolean(), eq(false));
            verify(engine, never()).cancel();
            var aim = mock(InputOverrideHandler.AimHit.class);
            drawers.when(() -> FunctionalDrawer.aim(mc, box, tile, 0)).thenReturn(aim);
            when(engine.getState()).thenReturn(NavigationEngine.State.PATHING);
            when(engine.settlingFlight(mc)).thenReturn(true);
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine, never()).cancel();
            mc.thePlayer.posY = 66;
            when(engine.settlingFlight(mc)).thenReturn(false);
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine).cancel();
            bridge.when(() -> StorageDrawerBridge.canAimTake(mc, box, tile, 0)).thenReturn(true);
            bridge.when(() -> StorageDrawerBridge.sendTakeClick(mc, box, tile, 0, false)).thenReturn(failure);
            assertEquals(FAILED, fetch.tick(mc));
            assertTrue(fetch.canTryOtherStorage(), fetch::getFailureReason);
            assertEquals(failure.reason() + " @" + box, fetch.skipReason());
            var remember = ProductionJob.class.getDeclaredMethod("rememberSkip", StorageFetchAction.class);
            remember.setAccessible(true);
            remember.invoke(job, fetch);
            var report = job.busSupplyReport(new ActiveMachineRun(stage, machine, 0));
            assertTrue(report.subtitle().contains(fetch.skipReason()), report::subtitle);
            assertTrue(report.detail().contains(input.toString()));
        }
    }

    @ParameterizedTest @CsvSource({"readOnly,范围内没有可写入仓储", "full,可写仓储均已满", "protected,无杂物可卸"})
    void blockedOffloadExplainsItselfOnCardInChatAndInLog(String scenario, String expected) throws Exception {
        var job = new ProductionJob(plan);
        var stageIndex = ProductionJob.class.getDeclaredField("offloadForFetchStage");
        stageIndex.setAccessible(true);
        stageIndex.setInt(job, 0);
        var bag = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 36; i++) bag[i] = sample.copy();
        try (var registry = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var config = mockStatic(StorageAccessConfig.class);
             var storage = mockStatic(UnifiedStorageBridge.class);
             var lang = mockStatic(RtsI18n.class, CALLS_REAL_METHODS);
             var tasks = mockStatic(TaskManager.class);
             var log = mockStatic(FailureLog.class);
             var nav = mockStatic(NavigationEngine.class)) {
            registry.when(StationRegistry::get).thenReturn(stations);
            config.when(StorageAccessConfig::get).thenReturn(rules);
            nav.when(NavigationEngine::get).thenReturn(mock(NavigationEngine.class));
            lang.when(RtsI18n::isChinese).thenReturn(true);
            when(stations.getStationsOfType(StationType.STORAGE)).thenReturn(List.of(WorldStation.storage(box, "box")));
            when(rules.isStorageWritable(box, null)).thenReturn(!scenario.equals("readOnly"));
            when(stations.getKnownFreeSlots(box)).thenReturn(scenario.equals("full") ? 0 : 27);
            var offload = ProductionJob.class.getDeclaredMethod("continueOffloadForFetch", Minecraft.class);
            offload.setAccessible(true);
            offload.invoke(job, mc);
            var report = job.taskReport();
            assertEquals(TaskReport.State.HELD, report.state());
            assertTrue(report.subtitle().contains(expected), report::subtitle);
            tasks.verify(() -> TaskManager.sendChat(contains(expected)));
            log.verify(() -> FailureLog.record(same(mc), eq("合成暂停"), anyString(), contains(expected)));
        }
    }

    @Test void preferIdleButTakeOverOnlyPermittedUnreservedBusyMachine() {
        var dispatch = new MachineDispatch(plan, new boolean[1], Map.of());
        var pos = machine.pos;
        when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        when(rules.isPublicStationPermitted(machine, box)).thenReturn(true);
        try (var gt = mockStatic(GtMachineInspector.class)) {
            gt.when(() -> GtMachineInspector.isMachineActive(tile)).thenReturn(true);
            dispatch.beginDispatch(0);
            var idle = WorldStation.gtMachine(box, machine.machineId, "idle", 1, 0, -1);
            when(rules.isPublicStationPermitted(idle, box)).thenReturn(true);
            assertSame(idle, dispatch.findMachine(stage, box, mc.theWorld, List.of(machine, idle), rules));
            assertSame(machine, dispatch.findMachine(stage, box, mc.theWorld, List.of(machine), rules));
            when(rules.isPublicStationPermitted(machine, box)).thenReturn(false);
            assertNull(dispatch.findMachine(stage, box, mc.theWorld, List.of(machine), rules));
            when(rules.isPublicStationPermitted(machine, box)).thenReturn(true);
            dispatch.queueMachines(List.of(new ActiveMachineRun(stage, machine, 0)));
            assertNull(dispatch.findMachine(stage, box, mc.theWorld, List.of(machine), rules));
            var report = dispatch.waitReport("dust", 1, 10, false);
            assertNotNull(report);
            assertTrue(report.subtitle().contains(machine.displayName + " @" + pos), report::subtitle);
        }
    }
}
