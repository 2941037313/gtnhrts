package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.production.execution.actions.ProductionLineAction;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.VirtualMachineShadowManager;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import ganymedes01.etfuturum.inventory.ContainerChestGeneric;
import ganymedes01.etfuturum.tileentities.TileEntityBarrel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LineBarrelHarvestTest {
    private static final BlockPos3 MILL = new BlockPos3(4, 76, 28), BOX = MILL.offset(0, -1, 0);
    private final Minecraft mc = mock(Minecraft.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final Item steel = new Item().setHasSubtypes(true);
    private final ItemKey plate = ItemKeyAdapter.fromStack(plates(1));
    private final ItemKey ingot = ItemKeyAdapter.fromStack(new ItemStack(steel, 1, 11305));
    private final ClickReceipts receipts = ClickReceipts.live();
    private final MockedStatic<Loader> loader = mockStatic(Loader.class);
    private final MockedStatic<StationRegistry> registry = mockStatic(StationRegistry.class);
    private final MockedStatic<StorageAccessConfig> access = mockStatic(StorageAccessConfig.class);
    private final MockedStatic<ProductionLineStore> lines = mockStatic(ProductionLineStore.class);
    private final MockedStatic<HeadlessContainerHelper> windows = mockStatic(HeadlessContainerHelper.class);
    private MockedConstruction<WalkAndOpenAction> walks;
    private ActiveMachineRun run;
    private TileEntityBarrel barrel;
    private Container window;
    private int opens;
    private short sent, accepted;
    private boolean sync = true;

    private ItemStack plates(int count) { return new ItemStack(steel, count, 17305); }

    private void rebuild(int count, int meta) {
        if (barrel != null) barrel.invalidate();
        barrel = spy(new TileEntityBarrel());
        barrel.setWorldObj(mc.theWorld);
        barrel.xCoord = BOX.x;
        barrel.yCoord = BOX.y;
        barrel.zCoord = BOX.z;
        // 夹具默认只有 27 格。扩成现场的 90 格，钢板在第一格，其余均空。
        doReturn(90).when(barrel).getSizeInventory();
        doReturn(null).when(barrel).getStackInSlot(intThat(i -> i >= 27));
        barrel.setInventorySlotContents(0, plates(count));
        when(mc.theWorld.getTileEntity(BOX.x, BOX.y, BOX.z)).thenReturn(barrel);
        when(mc.theWorld.getBlockMetadata(BOX.x, BOX.y, BOX.z)).thenReturn(meta);
    }

    @BeforeEach void start() {
        mc.thePlayer = player;
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.blockExists(BOX.x, BOX.y, BOX.z)).thenReturn(true);
        player.inventory = bag;
        player.openContainer = player.inventoryContainer = mock(ContainerPlayer.class);
        when(mc.getNetHandler()).thenReturn(link);
        var station = WorldStation.gtMachine(MILL, "gt.recipe.bender", "卷板机", 1, 1, -1);
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(ingot, 1)), List.of(), false, plate, 1, List.of());
        run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 9, 9,
                Map.of(ingot, 9), List.of()), 0);
        run.boundLine = ProductionLine.singleMachineProxy("mill", "卷板机", MILL, List.of(),
                List.of(ProductionLine.PortBinding.generic(BOX, ProductionLine.PortRole.OUTPUT_PORT)), null);
        var store = mock(ProductionLineStore.class);
        lines.when(ProductionLineStore::get).thenReturn(store);
        when(store.getLine("mill")).thenReturn(run.boundLine);
        var rules = mock(StorageAccessConfig.class);
        access.when(StorageAccessConfig::get).thenReturn(rules);
        when(rules.isLinePermitted(run.boundLine)).thenReturn(true);
        when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
        when(rules.isLinePortPermitted(run.boundLine, BOX)).thenReturn(true);
        when(rules.isAvailableForPort(BOX, true)).thenReturn(true);
        var stations = mock(StationRegistry.class);
        registry.when(StationRegistry::get).thenReturn(stations);
        when(stations.storageEvidence(BOX)).thenAnswer(c -> run.loadedOnce ?
                new StationRegistry.StorageEvidence(StationRegistry.Confidence.UNKNOWN, "", 0L, false) :
                new StationRegistry.StorageEvidence(StationRegistry.Confidence.CONFIRMED, "LOCAL",
                        System.currentTimeMillis(), true));
        when(stations.getEffectiveStoredCountInOrPairedChest(mc.theWorld, BOX, plate)).thenReturn(60);
        windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc))
                .thenAnswer(c -> player.openContainer == player.inventoryContainer ? null : player.openContainer);
        windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc))
                .thenAnswer(c -> player.openContainer = player.inventoryContainer);
        walks = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
            assertEquals(BOX, context.arguments().get(0));
            when(walk.tick(mc)).thenAnswer(c -> openBarrel());
        });
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int id = call.getArgument(0), slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            assertSame(window, player.openContainer);
            assertEquals(window.windowId, id);
            var result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, id, slot, button, mode, ++sent);
            return result;
        });
        receipts.reset();
        ClickReceipts.enterDispatch();
        rebuild(60, 8);
        finish(collect());
        assertEquals(60, run.baselineOutputSnapshot.get(BOX));
        assertTrue(walks.constructed().isEmpty(), "投料前读原有库存不能寻路");
        assertEquals(0, opens);
        assertEquals(0, sent);
        // 直投已经结束，之前的窗口合计确认七块。
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(ingot, 0);
        run.collectedOutput = 7;
        bag.mainInventory[9] = plates(7);
    }

    @AfterEach void stop() {
        VirtualMachineShadowManager.get().removeByLineId(run.boundLine.id);
        ClickReceipts.leaveDispatch();
        receipts.reset();
        walks.close();
        windows.close();
        lines.close();
        access.close();
        registry.close();
        loader.close();
    }

    private IExecutionStep.Status openBarrel() {
        assertSame(player.inventoryContainer, player.openContainer);
        player.openContainer = window = new ContainerChestGeneric(bag, barrel);
        window.windowId = 68 + ++opens;
        if (sync) syncWindow();
        return DONE;
    }

    private void syncWindow() {
        ChestWindowSync.applied(window, window.windowId, window.inventorySlots.size());
    }

    private ProductionLineAction collect() {
        return new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.COLLECT_OR_TOPUP);
    }

    private void open(IExecutionStep action) {
        for (int t = 0; t < 40 && player.openContainer == player.inventoryContainer; t++)
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        assertSame(window, player.openContainer);
    }

    private void acknowledge() {
        while (accepted < sent) receipts.confirmed(link, window.windowId, ++accepted, true);
    }

    private void finish(IExecutionStep action) {
        for (int t = 0; t < 80; t++) {
            poll();
            var state = action.tick(mc);
            if (state == DONE) return;
            assertEquals(RUNNING, state, action::getFailureReason);
        }
        fail(action.getStatusText());
    }

    private void check(int received) {
        assertEquals(received, run.collectedOutput);
        assertEquals(received, JobRecoveryManager.countTargetInInventory(mc, plate));
        assertEquals(60, run.baselineOutputSnapshot.get(BOX));
        assertEquals(60, window.getSlot(0).getStack().stackSize);
        assertNull(bag.getItemStack());
        assertEquals(0, run.remainingItemsToLoad.get(ingot));
        assertEquals(9 - received, JobRecoveryManager.outstandingOutput(run));
    }

    @Test void idleWindow69ClosesBeforeFirstClickThenReceivesTwoSeparatePlates() {
        var action = collect();
        open(action);
        assertEquals(69, window.windowId);
        assertFalse(action.hasPendingTransfer());
        player.openContainer = player.inventoryContainer;
        rebuild(61, 0);
        assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        assertEquals(0, sent);
        assertEquals(7, run.collectedOutput);
        finish(action);
        check(8);
        rebuild(61, 8);
        finish(collect());
        check(9);
        assertEquals(3, opens);
    }

    private JobRecoveryManager.RecoverySnapshot checkpoint() {
        var plan = ProductionPlan.ok(plate, 9, List.of(run.stage), Map.of(), Map.of(), null);
        var job = spy(new ProductionJob(plan));
        doReturn(List.of(run)).when(job).getRunningRunsSnapshot();
        return new JobRecoveryManager.RecoverySnapshot(plate, 9, 0, true, List.of(), 0).checkpointJob(mc, true, job);
    }

    private ActiveMachineRun next(JobRecoveryManager.RecoverySnapshot snap) {
        var delivery = snap.pendingDeliveries.get(0);
        int missing = delivery.missing(JobRecoveryManager.countTargetInInventory(mc, plate), pos -> false);
        return snap.nextPickup(mc, delivery, missing);
    }

    @Test void restartRetainsOnlyTheTwoOutstandingPlatesAndTheOriginalSixty(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var file = dir.resolve("resume").toFile();
        var snapshot = checkpoint();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var loaded = JobRecoveryManager.readSnapshot(file);
        assertNotNull(loaded);
        assertEquals(2, loaded.pendingDeliveries.get(0).quantity());
        assertEquals(7, loaded.confirmedOutput);
        assertTrue(loaded.transfers().outputHint(plate).contains("60"));
        assertTrue(loaded.transfers().outputHint(ingot).isEmpty());
        assertNull(next(loaded), "a coordinate on disk is not a live tile identity");
    }

    @Test void proxyResumesOnlyItsUncollectedByproductAndNeverCreditsOldStock() {
        var dust = ItemKey.of("test:rutile");
        var recipe = new RecipeStep("mill", RecipeStep.Kind.GT_MACHINE, run.assignedStation.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(ingot, 1)), List.of(), false, plate, 1,
                List.of(new RecipeStep.ItemAmount(dust, 2)));
        var stage = new ProductionPlan.PlannedStage(0, recipe, run.assignedStation, 96, 96, Map.of(ingot, 96), List.of());
        var batch = new ActiveMachineRun(stage, 0);
        batch.boundLine = run.boundLine;
        batch.loadedOnce = true;
        batch.remainingItemsToLoad.put(ingot, 0);
        batch.collectedOutput = 96;
        batch.baselineOutputSnapshot.put(BOX, 60);
        batch.lineBaselines.put(dust, Map.of(BOX, 1728));
        batch.lineExtras.put(dust, 128);
        assertFalse(batch.lineOutputsComplete());
        var plan = ProductionPlan.ok(plate, 96, List.of(stage), Map.of(), Map.of(), null);
        var origin = new JobRecoveryManager.RecoverySnapshot(plate, 96, 0, true, List.of(), 0)
                .withIntermediates(new OrderIntermediates(Map.of(dust, new OrderIntermediates.Balance(40, 0))));
        var snap = origin.withProgress(plan, i -> false, List.of(batch), key -> key.equals(dust) ? 168 : 96);
        assertEquals(1, snap.pendingDeliveries.size());
        var extra = snap.pendingDeliveries.get(0);
        assertEquals(dust, extra.item());
        assertEquals(64, extra.quantity());
        assertEquals(128, snap.intermediates.available(key -> 168).get(dust));
        assertTrue(JobRecoveryManager.RecoverySnapshot.canCollect(batch, extra));
        batch.lineExtras.put(dust, 192);
        assertTrue(batch.lineOutputsComplete());
        assertFalse(JobRecoveryManager.RecoverySnapshot.canCollect(batch, extra));
    }

    @Test void cutterOrderKeepsAllNineIntermediatePlatesWithoutCreditingTheCutter() {
        var cutter = ItemKey.of("test:cutter");
        var plan = ProductionPlan.ok(cutter, 1, List.of(run.stage), Map.of(), Map.of(), null);
        var job = spy(new ProductionJob(plan));
        doReturn(List.of(run)).when(job).getRunningRunsSnapshot();
        var snap = new JobRecoveryManager.RecoverySnapshot(cutter, 1, 0, true, List.of(), 0)
                .withIntermediates(new OrderIntermediates(Map.of(plate, new OrderIntermediates.Balance(0, 0))))
                .checkpointJob(mc, true, job);
        for (int received = 8; received <= 9; received++) {
            rebuild(61, 0);
            assertSame(run, next(snap));
            finish(MachineRecoveryHarvestAction.collectLine(run));
            check(received);
        }
        var resumed = snap.deliveriesReceived().afterHarvest(0);
        assertEquals(1, resumed.computeRemaining(0));
        assertEquals(Map.of(plate, 9), resumed.intermediates.available(key -> JobRecoveryManager.countTargetInInventory(mc, key)));
        assertFalse(resumed.needsHarvest());
    }

    @Test void ordinaryChestRetainsItsSinglePassRule() {
        var tile = new net.minecraft.tileentity.TileEntityChest();
        when(mc.theWorld.getTileEntity(BOX.x, BOX.y, BOX.z)).thenReturn(tile);
        run.baselineOutputHosts.put(BOX, new ActiveMachineRun.OutputHost(tile, link, null));
        var snap = checkpoint();
        assertSame(run, next(snap));
        run.emptyCollectVisits++;
        assertNull(next(snap));
        assertNull(next(snap));
        run.collectedOutput++;
        bag.mainInventory[9] = plates(8);
        assertNull(next(snap));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void continueReusesThePreloadBarrelAndAllNineFedBatches(boolean separate) {
        var snap = checkpoint();
        assertEquals(2, snap.pendingDeliveries.get(0).quantity());
        rebuild(separate ? 61 : 62, 0);
        assertSame(run, next(snap));
        finish(MachineRecoveryHarvestAction.collectLine(run));
        if (separate) {
            check(8);
            rebuild(61, 8);
            assertSame(run, next(snap));
            finish(MachineRecoveryHarvestAction.collectLine(run));
        }
        check(9);
        assertNull(next(snap));
        assertEquals(9, snap.deliveriesReceived().confirmedOutput);
    }

    @Test void manualPartialReceiptLowersTheSameLiveQuotaOnlyOnce() {
        var snap = checkpoint();
        var delivery = snap.pendingDeliveries.get(0);
        bag.mainInventory[9] = plates(8);
        assertNull(snap.manualPickup(mc, delivery, BOX, 60, 59, 1));
        assertNull(snap.manualPickup(mc, delivery, BOX, 62, 60, 1));
        var rules = StorageAccessConfig.get();
        when(rules.isLinePortPermitted(run.boundLine, BOX)).thenReturn(false);
        assertNull(snap.manualPickup(mc, delivery, BOX, 62, 61, 1));
        when(rules.isLinePortPermitted(run.boundLine, BOX)).thenReturn(true);
        assertSame(run, snap.manualPickup(mc, delivery, BOX, 62, 61, 1));
        assertNull(snap.manualPickup(mc, delivery, BOX, 62, 61, 1));
        assertEquals(8, run.collectedOutput);
        var partial = checkpoint();
        assertEquals(8, partial.confirmedOutput);
        assertEquals(1, partial.pendingDeliveries.get(0).quantity());
        assertSame(run, next(snap));
        rebuild(61, 0);
        finish(MachineRecoveryHarvestAction.collectLine(run));
        check(9);
        assertFalse(checkpoint().awaitsDelivery());
    }

    @Test void emptyVisitAndUnrelatedInventoryGainCannotTriggerMorePickups() {
        var snap = checkpoint();
        bag.mainInventory[9] = plates(8);
        assertNull(next(snap));
        bag.mainInventory[9] = plates(7);
        assertSame(run, next(snap));
        assertNull(next(snap));
        assertNull(next(snap));
        finish(MachineRecoveryHarvestAction.collectLine(run));
        check(7);
        assertNull(next(snap));
        assertTrue(snap.awaitsDelivery());
        assertEquals(0, sent);
        rebuild(62, 0);
        assertSame(run, next(snap), "首次空跑后手动继续仍能取原来的两块");
        finish(MachineRecoveryHarvestAction.collectLine(run));
        check(9);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unloadedBarrelIsCheckedWhenThePlayerArrives(boolean recovery) {
        IExecutionStep action = recovery ? MachineRecoveryHarvestAction.collectLine(next(checkpoint())) : collect();
        when(mc.theWorld.blockExists(BOX.x, BOX.y, BOX.z)).thenReturn(false);
        when(mc.theWorld.getTileEntity(BOX.x, BOX.y, BOX.z)).thenReturn(null);
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        assertEquals(0, opens);
        for (int t = 0; t < 30 && walks.constructed().isEmpty(); t++)
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        assertEquals(0, opens);
        var walk = walks.constructed().get(walks.constructed().size() - 1);
        doReturn(RUNNING).when(walk).tick(mc);
        assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        when(mc.theWorld.blockExists(BOX.x, BOX.y, BOX.z)).thenReturn(true);
        rebuild(62, 0);
        doAnswer(c -> openBarrel()).when(walk).tick(mc);
        finish(action);
        check(9);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void lastPlateCanArriveWhileReadingOrAfterAnEmptyVisit(boolean late) {
        var snap = checkpoint();
        rebuild(61, 0);
        finish(MachineRecoveryHarvestAction.collectLine(next(snap)));
        check(8);
        int clicks = sent;
        var retry = MachineRecoveryHarvestAction.collectLine(next(snap));
        open(retry);
        if (late) {
            finish(retry);
            assertNull(next(snap), "空跑后自动收货应当停下");
            assertTrue(snap.awaitsDelivery());
            check(8);
            assertSame(run, next(snap), "再次继续仍能凭原记录取最后一块");
            retry = MachineRecoveryHarvestAction.collectLine(run);
            open(retry);
        } else {
            for (int t = 0; t < 10; t++) assertEquals(RUNNING, retry.tick(mc));
        }
        assertEquals(clicks, sent);
        window.getSlot(0).putStack(plates(61));
        finish(retry);
        check(9);
    }

    @Test void reopenedWindowWaitsForItsOwnFullContents() {
        var action = collect();
        open(action);
        player.openContainer = player.inventoryContainer;
        rebuild(62, 0);
        sync = false;
        open(action);
        for (int t = 0; t < 4; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(0, sent);
        window.getSlot(0).putStack(plates(61));
        syncWindow();
        finish(action);
        check(8);
    }

    @Test void closeInTheNormalClosingPhaseAdvancesWithoutReopening() {
        var action = collect();
        open(action);
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(RUNNING, action.tick(mc));
        player.openContainer = player.inventoryContainer;
        rebuild(60, 0);
        finish(action);
        assertEquals(1, opens);
        assertEquals(0, sent);
        check(7);
    }

    @Test void repeatedClosuresStopAfterTwoReopensWithTheOriginalBalance() {
        var action = collect();
        for (int i = 0; i < 3; i++) {
            open(action);
            player.openContainer = player.inventoryContainer;
            rebuild(60, i % 2 * 8);
            assertEquals(i < 2 ? RUNNING : FAILED, action.tick(mc));
        }
        assertEquals(0, sent);
        check(7);
    }

    @ParameterizedTest @ValueSource(strings = {"world", "link", "block", "meta", "size", "type", "pos", "owner",
            "otherWindow", "windowId", "manual", "cursor"})
    void differentContainerOrPlayerInteractionCannotBeAdopted(String change) {
        barrel.setInventorySlotContents(0, plates(62));
        var action = collect();
        open(action);
        player.openContainer = player.inventoryContainer;
        var owner = barrel;
        rebuild(62, 0);
        switch (change) {
            case "world" -> barrel.setWorldObj(mock(WorldClient.class));
            case "link" -> when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
            case "block" -> when(mc.theWorld.getBlock(BOX.x, BOX.y, BOX.z)).thenReturn(mock(net.minecraft.block.Block.class));
            case "meta" -> when(mc.theWorld.getBlockMetadata(BOX.x, BOX.y, BOX.z)).thenReturn(1);
            case "size" -> doReturn(27).when(barrel).getSizeInventory();
            case "type" -> when(mc.theWorld.getTileEntity(BOX.x, BOX.y, BOX.z)).thenReturn(new net.minecraft.tileentity.TileEntityChest());
            case "pos" -> barrel.xCoord++;
            case "owner" -> owner.zCoord++;
            case "otherWindow" -> {
                player.openContainer = new ContainerChestGeneric(bag, barrel);
                player.openContainer.windowId = window.windowId;
            }
            case "windowId" -> window.windowId++;
            case "manual" -> windows.when(() -> HeadlessContainerHelper.shouldYieldContainerActions(mc)).thenReturn(true);
            case "cursor" -> bag.setItemStack(plates(1));
        }
        var current = player.openContainer;
        assertEquals(FAILED, action.tick(mc));
        assertSame(current, player.openContainer);
        assertEquals(7, run.collectedOutput);
        assertEquals(0, sent);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void actualReplacementBetweenVisitsCannotSupplyTheLastTwo(boolean recovery) {
        rebuild(62, 1);
        IExecutionStep action = recovery ? MachineRecoveryHarvestAction.collectLine(run) : collect();
        for (int i = 0; i < 35; i++) {
            if (action.tick(mc) == FAILED) {
                assertEquals(7, run.collectedOutput);
                assertEquals(0, sent);
                assertTrue(opens <= 1);
                return;
            }
        }
        fail("更换朝向后沿用了旧桶底数");
    }

    private void poll() {
        if (!receipts.unsettled()) return;
        acknowledge();
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, window.windowId));
        receipts.reset();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rebuildWhileSplittingKeepsOnlyTheNewPlate(boolean returnCursor) {
        rebuild(61, 0);
        var action = collect();
        open(action);
        assertEquals(RUNNING, action.tick(mc));
        assertNotNull(bag.getItemStack());
        poll();
        rebuild(60, 8);
        if (returnCursor) {
            var recovery = action.recoverCursor(mc);
            assertNotNull(recovery);
            rebuild(60, 0);
            for (int t = 0; t < 30; t++) {
                if (recovery.tick(mc)) break;
                poll();
            }
            assertFalse(action.hasPendingTransfer());
        }
        finish(action);
        check(8);
    }

    private void sendThroughReturn(IExecutionStep action) {
        rebuild(62, 0);
        open(action);
        for (int t = 0; t < 30; t++) {
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            if (receipts.unsettled() && bag.getItemStack() == null) {
                assertEquals(60, window.getSlot(0).getStack().stackSize);
                assertEquals(9, bag.mainInventory[9].stackSize);
                assertEquals(7, run.collectedOutput);
                return;
            }
            poll();
        }
        fail("没有发出最后一次余量归还点击");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void allAcceptedBeforeWindowLossCreditsTheExactSplitOnce(boolean recovery) throws ReflectiveOperationException {
        IExecutionStep action = recovery ? MachineRecoveryHarvestAction.collectLine(run) : collect();
        sendThroughReturn(action);
        int clicks = sent;
        acknowledge();
        player.openContainer = player.inventoryContainer;
        rebuild(60, 8);
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(link, player.openContainer, 0));
        var job = new ProductionJob(ProductionPlan.ok(plate, 9, List.of(run.stage), Map.of(), Map.of(), null));
        var step = ProductionJob.class.getDeclaredField("activeStep");
        step.setAccessible(true);
        step.set(job, action);
        java.util.function.BooleanSupplier settle = () -> action instanceof MachineRecoveryHarvestAction harvest
                ? harvest.tryReconcileWindowLoss(mc, true) : job.tryAcceptBeforeWindowLoss(mc);
        bag.mainInventory[9].stackSize--;
        assertFalse(settle.getAsBoolean());
        bag.mainInventory[9].stackSize++;
        assertTrue(settle.getAsBoolean());
        assertFalse(settle.getAsBoolean());
        receipts.reset();
        finish(action);
        assertEquals(1, opens);
        assertEquals(clicks, sent);
        check(9);
    }

    @Test void closeAfterReceiptPollRequiresNoExtraClick() {
        var action = collect();
        sendThroughReturn(action);
        int clicks = sent;
        poll();
        player.openContainer = player.inventoryContainer;
        finish(action);
        assertEquals(clicks, sent);
        check(9);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "connection", "cursor", "otherItem", "extra", "otherBatch", "unfinished"})
    void uncertainWithdrawalIsNeitherCreditedNorReplayed(String change) {
        var action = collect();
        if (change.equals("unfinished")) {
            rebuild(62, 0);
            open(action);
            assertEquals(RUNNING, action.tick(mc));
            bag.setItemStack(null);
            bag.mainInventory[9] = plates(9);
        } else sendThroughReturn(action);
        int clicks = sent;
        if (!change.equals("missing")) acknowledge();
        player.openContainer = player.inventoryContainer;
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(link, player.openContainer, 0));
        switch (change) {
            case "connection" -> when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
            case "cursor" -> bag.setItemStack(plates(1));
            case "otherItem" -> {
                var tag = new net.minecraft.nbt.NBTTagCompound();
                tag.setString("owner", "other");
                bag.mainInventory[9].setTagCompound(tag);
            }
            case "extra" -> bag.mainInventory[9].stackSize++;
            case "otherBatch" -> {
                receipts.reset();
                receipts.beginOverlay(link, window, window.windowId);
                receipts.sent(link, window.windowId, 0, 0, 0, (short) 98);
                assertTrue(receipts.endOverlay());
                receipts.confirmed(link, window.windowId, (short) 98, true);
                receipts.poll(link, player.openContainer, 0);
            }
        }
        assertFalse(action.tryAcceptBeforeWindowLoss(mc));
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        assertTrue(action.hasPendingTransfer());
        assertEquals(7, run.collectedOutput);
        assertEquals(clicks, sent);
    }
}
