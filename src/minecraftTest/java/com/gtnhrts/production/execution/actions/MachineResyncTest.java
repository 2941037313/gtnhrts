package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import net.minecraftforge.fluids.FluidTank;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import com.gtnhrts.production.execution.actions.MachineTransfer.Kind;
import com.gtnhrts.production.execution.actions.MachineTransfer.Solid;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.interaction.click.GuiClickDriver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.gtnhrts.interaction.click.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercise the real click, prediction, full-window/cursor resync and machine ledger in order. */
class MachineResyncTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic machine = new InventoryBasic("machine", false, 9);
    private final ContainerChest window = new ContainerChest(bag, machine);
    private final Slot slot = window.getSlot(0);
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ClickReceipts receipts = ClickReceipts.live();
    private final Item item = new Item();
    private short id;
    private int settled = -1;

    @BeforeEach void start() {
        receipts.reset();
        mc.thePlayer = player;
        player.inventory = bag;
        player.openContainer = window;
        window.windowId = 7;
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int index = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            var result = window.slotClick(index, button, mode, player);
            receipts.sent(link, 7, index, button, mode, ++id);
            return result;
        });
        ClickReceipts.enterDispatch();
    }

    @AfterEach void finish() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
    }

    private ClickReceipts.Outcome resync() {
        assertEquals(1, id);
        receipts.confirmed(link, 7, id, false);
        assertFalse(receipts.canReturnCursor(link, window, 7));
        receipts.windowApplied(link, window, 7);
        assertEquals(PENDING, receipts.poll(link, window, 7));
        assertFalse(receipts.canReturnCursor(link, window, 7));
        receipts.cursorApplied(link, window);
        var result = receipts.poll(link, window, 7);
        assertEquals(result == REJECTED, receipts.canReturnCursor(link, window, 7));
        assertFalse(receipts.canReturnCursor(new Object(), window, 7));
        assertFalse(receipts.canReturnCursor(link, window, 8));
        assertFalse(receipts.canReturnCursor(link, new Object(), 7));
        assertEquals(1, id, "never replay a rejected click");
        return result;
    }

    private final BlockPos3 bus = new BlockPos3(1, 64, 0);

    @org.junit.jupiter.api.Test void automaticOutputExcludesExistingStockAndKnownReceipts() {
        var key = ItemKey.of("test:auto-output");
        var run = outputRun(key, ItemKey.of("test:extra"));
        run.rememberOutputBag(4);
        run.loadedOnce = true;
        assertEquals(0, run.unrecordedOutput(5));
        run.everSawActivity = true;
        assertEquals(0, run.unrecordedOutput(4));
        com.gtnhrts.production.execution.ItemMovements.move(
                com.gtnhrts.production.execution.ItemMovements.Action.FETCH, key, 1, "storage", "bag");
        assertEquals(0, run.unrecordedOutput(5));
        assertEquals(1, run.unrecordedOutput(6));
        run.collectedOutput++;
        com.gtnhrts.production.execution.ItemMovements.move(
                com.gtnhrts.production.execution.ItemMovements.Action.RECEIVE, key, 1, "machine", "bag");
        assertEquals(0, run.unrecordedOutput(6));
        assertEquals(1, run.unrecordedOutput(20));
    }

    @Test void outputPassedOnToAnotherMachineIsCreditedOnceEvenIfTheBagIsEmpty() {
        var key = ItemKey.of("test:intermediate");
        var run = outputRun(key, ItemKey.of("test:extra"));
        run.rememberOutputBag(2);
        run.loadedOnce = run.everSawActivity = true;
        com.gtnhrts.production.execution.ItemMovements.move(
                com.gtnhrts.production.execution.ItemMovements.Action.LOAD, key, 2, "bag", "next");
        assertEquals(0, run.unrecordedOutput(0)); // 原有两件投出
        com.gtnhrts.production.execution.ItemMovements.move(
                com.gtnhrts.production.execution.ItemMovements.Action.LOAD, key, 1, "bag", "next");
        assertEquals(1, run.unrecordedOutput(0));
        run.collectedOutput = 1;
        assertEquals(0, run.unrecordedOutput(0));
    }

    private ActiveMachineRun outputRun(ItemKey primary, ItemKey byproduct) {
        String id = "gt.recipe.centrifuge";
        var pos = new BlockPos3(0, 64, 0);
        var station = byproduct == null
                ? WorldStation.gtMultiblock(pos, id, "Centrifuge", 1, 1, 0, false,
                        List.of(), List.of(), List.of(bus), List.of(), primary.isFluid() ? List.of(bus) : List.of())
                : WorldStation.gtMachine(pos, id, "Centrifuge", 1, 1, -1);
        var recipe = new RecipeStep("spin", RecipeStep.Kind.GT_MACHINE, id, 1, -1, 20,
                List.of(), List.of(), false, primary, 1,
                byproduct == null ? List.of() : List.of(new RecipeStep.ItemAmount(byproduct, 1)));
        return new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 2, 2,
                Map.of(), List.of()), 0);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void singleMachineChecksActualOutputBeforeLeavingForATimedPickup(boolean ready) {
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var run = spy(outputRun(ItemKey.of("test:main"), ItemKey.of("test:byproduct")));
        doReturn(true).when(run).directOperationPermitted();
        run.loadedOnce = run.outputBoxesChecked = true;
        var sync = mock(com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync.class);
        when(sync.received(window, "machineActive")).thenReturn(true);
        when(sync.received(window, "progressTime")).thenReturn(10);
        when(sync.received(window, "maxProgressTime")).thenReturn(20);
        if (ready) slot.putStack(new ItemStack(item, 1, 0));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        slots.machineOutputSlots.clear();
        slots.machineOutputSlots.add(slot);
        try (var adapter = mockStatic(ContainerSlotAdapter.class);
             var received = mockStatic(com.gtnhrts.interaction.window.ChestWindowSync.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                     when(walk.tick(mc)).thenReturn(IExecutionStep.Status.RUNNING));
             var reads = mockConstruction(com.gtnhrts.world.RemoteMteGuiProbe.Read.class, (read, context) ->
                     when(read.pending(eq(mc), any())).thenAnswer(call -> {
                         java.util.function.BiConsumer<com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync,
                                 net.minecraft.inventory.Container> receive = call.getArgument(1);
                         receive.accept(sync, window);
                         return false;
                     }))) {
            received.when(() -> com.gtnhrts.interaction.window.ChestWindowSync.received(window)).thenReturn(true);
            adapter.when(() -> ContainerSlotAdapter.inspect(window, run.assignedStation, null))
                    .thenReturn(slots);
            var action = new MachineProcessAction(run, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, Map.of());
            assertEquals(ready ? IExecutionStep.Status.RUNNING : IExecutionStep.Status.DONE, action.tick(mc));
            assertEquals(1, reads.constructed().size());
            verify(walks.constructed().get(0), times(ready ? 1 : 0)).tick(mc);
            assertEquals(0, run.collectedOutput);
            assertEquals(0, id);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void sharedOutputClearsOldStockWithoutCreditingTheNewOrder(boolean beforeLoading) {
        var old = new ItemStack(item, 7);
        var target = beforeLoading ? com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(old) : ItemKey.of("test:target");
        var run = outputRun(target, null);
        run.sharedOutputPorts.add(bus);
        run.loadedOnce = !beforeLoading;
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        slots.machineOutputSlots.clear();
        slots.machineOutputSlots.add(slot);
        slot.putStack(old);
        var cleanup = new IdleOutputCleanup();
        assertEquals(IExecutionStep.Status.RUNNING, cleanup.tick(mc, window, slots, clicks, bus, run, !beforeLoading));
        assertEquals(1, id);
        receipts.confirmed(link, 7, id, true);
        assertEquals(CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        var result = IExecutionStep.Status.RUNNING;
        for (int i = 0; i < 12 && result == IExecutionStep.Status.RUNNING; i++)
            result = cleanup.tick(mc, window, slots, clicks, bus, run, !beforeLoading);
        assertEquals(IExecutionStep.Status.DONE, result, cleanup.failure);
        assertEquals(7, MachineTransfer.carried(bag, new ItemStack(item)));
        assertFalse(slot.getHasStack());
        assertEquals(0, run.collectedOutput);
        assertEquals(1, id);
    }

    @ParameterizedTest @ValueSource(strings = {"direct", "external", "incomplete", "lateZero", "missing", "offAfterLoad", "advancing",
            "minor", "externalMinor", "allBroken", "lampError", "noReply", "externalMissing"})
    void controllerTelemetryKeepsItsBatchWithoutWalking(String scenario) throws Exception {
        boolean advancing = scenario.equals("advancing");
        boolean external = scenario.startsWith("external") || scenario.equals("offAfterLoad") || advancing || scenario.equals("lampError");
        boolean missing = scenario.equals("missing") || scenario.equals("externalMissing");
        var pos = new BlockPos3(0, 64, 0);
        var furnace = WorldStation.gtMultiblock(pos, "gt.recipe.blastfurnace", "EBF", 3, 1000, 1800,
                false, List.of(), List.of(pos.down()), List.of(bus), List.of(), List.of());
        var attach = WorldStation.class.getDeclaredMethod("withBlastReport", com.gtnhrts.world.BlastFurnaceScan.Report.class);
        attach.setAccessible(true);
        var station = (WorldStation) attach.invoke(furnace, new com.gtnhrts.world.BlastFurnaceScan.Report(
                com.gtnhrts.world.BlastFurnaceScan.Issue.NONE, null, null, "coil", 1, 1800, 512, false, Map.of()));
        var recipe = new RecipeStep("smelt", RecipeStep.Kind.GT_MACHINE, station.machineId, 2, -1, 60,
                List.of(), List.of(), false, ItemKey.of("test:ingot"), 1, List.of());
        var dust = ItemKey.of("test:dust");
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 2, 2,
                Map.of(dust, 2), List.of()), 0);
        run.outputBoxesChecked = true;
        if (scenario.equals("offAfterLoad") || advancing || scenario.equals("lampError")) {
            run.loadedOnce = true;
            run.remainingItemsToLoad.put(dust, 0);
        }
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        when(mc.theWorld.blockExists(0, 64, 0)).thenReturn(true);
        var port = mock(MultiblockWindow.class);
        when(port.container()).thenReturn(window);
        when(port.valid(mc)).thenReturn(true);
        var rules = mock(StorageAccessConfig.class);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        when(rules.isPublicStationPermitted(same(station), any())).thenReturn(true);
        when(rules.stationAccess(same(station), any())).thenReturn(StorageAccessConfig.Access.ALLOWED);
        var sync = mock(com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync.class);
        when(sync.received(window, "powerSwitch")).thenReturn(!scenario.equals("offAfterLoad"));
        if (advancing) {
            when(sync.received(window, "progressTime")).thenReturn(5, 6, 7);
            when(sync.received(window, "maxProgressTime")).thenReturn(60);
        }
        if (scenario.equals("minor") || scenario.equals("externalMinor") || run.loadedOnce) {
            when(sync.received(window, "errorID")).thenReturn(1);
            when(sync.received(window, "machineActive")).thenReturn(run.loadedOnce);
        }
        if (scenario.equals("lampError")) {
            run.priorRecipeReports.put(pos, "");
            var checkResult = mock(gregtech.api.recipe.check.CheckRecipeResult.class);
            when(checkResult.getDisplayString()).thenReturn("heat too low");
            when(sync.received(window, "checkRecipeResult")).thenReturn(checkResult);
        }
        if (scenario.equals("allBroken")) when(sync.received(window, "errorID")).thenReturn(63);
        if (!missing && !scenario.equals("lateZero"))
            when(sync.received(window, "machine")).thenReturn(!scenario.equals("incomplete"));
        var replies = new java.util.concurrent.atomic.AtomicInteger();
        try (var access = mockStatic(StorageAccessConfig.class);
             var gt = mockStatic(GtMachineInspector.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var ports = mockStatic(MultiblockWindow.class);
             var walks = mockConstruction(WalkAndOpenAction.class);
             var reads = mockConstruction(com.gtnhrts.world.RemoteMteGuiProbe.Read.class, (read, context) -> {
                 assertEquals(pos, context.arguments().get(0));
                 when(read.pending(eq(mc), any())).thenAnswer(call -> {
                     if (scenario.equals("lateZero") && replies.incrementAndGet() < 30) return true;
                     java.util.function.BiConsumer<com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync,
                             net.minecraft.inventory.Container> receive = call.getArgument(1);
                     if (!scenario.equals("noReply")) receive.accept(sync, window);
                     return false;
                 });
             });
             var loader = mockStatic(cpw.mods.fml.common.Loader.class)) {
            access.when(StorageAccessConfig::get).thenReturn(rules);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, pos)).thenReturn(true);
            gt.when(() -> GtMachineInspector.controllerRecipeReady(mc.theWorld, pos, recipe)).thenReturn(true);
            gt.when(() -> GtMachineInspector.inspectFormedController(mc.theWorld, pos)).thenReturn(station);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(window);
            ports.when(() -> MultiblockWindow.capture(mc, pos, null, List.of(station))).thenReturn(port);
            if (scenario.equals("lampError")) {
                gt.when(() -> GtMachineInspector.isMachineActive(null)).thenReturn(true);
                run.updateActivity(mc, 1);
                run.updateActivity(mc, 2);
                assertFalse(run.needsBlastCheck());
                run.updateActivity(mc, run.waitLimit(true) + 2L);
                assertTrue(run.needsBlastCheck());
            }
            var direct = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
            var check = new BlastFurnaceCheck(run, station, run.loadedOnce);
            var status = IExecutionStep.Status.RUNNING;
            for (int i = 0; i < 140 && status == IExecutionStep.Status.RUNNING && (run.loadedOnce || run.priorRecipeReports.isEmpty()); i++) {
                if (i == 35 && scenario.equals("lateZero")) when(sync.received(window, "errorID")).thenReturn(0);
                status = external ? check.tick(mc) : direct.tick(mc);
            }
            assertTrue(walks.constructed().isEmpty());
            assertEquals(1, reads.constructed().size());
            if (advancing) {
                assertEquals(IExecutionStep.Status.DONE, status);
                assertFalse(run.isComplete());
            } else if (scenario.equals("incomplete") || scenario.equals("allBroken") || run.loadedOnce) {
                assertEquals(IExecutionStep.Status.FAILED, status);
                if (!run.loadedOnce) assertEquals(IExecutionStep.PreLoadFailure.MACHINE,
                        external ? check.failureKind() : direct.preLoadFailure());
                if (scenario.equals("lampError")) assertTrue(check.failure().contains("heat too low"), check::failure);
                if (scenario.equals("offAfterLoad")) assertTrue(check.failure().contains("开关")
                        || check.failure().contains("Switch off"), check::failure);
            } else {
                assertTrue(run.priorRecipeReports.containsKey(pos), direct::getFailureReason);
                if (external) assertEquals(IExecutionStep.Status.DONE, status);
            }
            assertEquals(run.loadedOnce ? 0 : 2, run.remainingItemsToLoad.get(dust));
            assertEquals(0, run.collectedOutput);
            assertEquals(0, id);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"before", "picked", "during", "invalid"})
    void busyDuringFluidCleanupFinishesOnlyThePendingDrain(String timing) {
        var run = outputRun(ItemKey.fluid("water"), null);
        run.outputBoxesChecked = true;
        var station = run.assignedStation;
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var controller = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(controller);
        var rules = mock(StorageAccessConfig.class);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        var port = mock(MultiblockWindow.class);
        when(port.valid(mc)).thenReturn(true);
        when(port.container()).thenReturn(window);
        when(port.port()).thenReturn(MultiblockTransfers.Port.OUTPUT_HATCH);
        var cell = new DirectFluidInputTest.Cell();
        bag.setInventorySlotContents(9, new ItemStack(cell));
        var backing = new FluidTank(32000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(false);
        backing.setFluid(DirectFluidInputTest.fluid(2000));
        tank.setValue(backing.getFluid(), false, false);
        var filled = new ItemStack(cell);
        cell.fill(filled, backing.getFluid(), true);
        try (var access = mockStatic(StorageAccessConfig.class);
             var readings = mockConstruction(StationRead.class, (read, context) ->
                     when(read.stock()).thenReturn(new com.gtnhrts.world.WorkshopObservations.Contents("MTEGUI",
                             System.currentTimeMillis(), List.of(new com.gtnhrts.world.MachineReading.Content(
                                     ItemKey.fluid("water"), 2000, 32000)), true, null)));
             var gt = mockStatic(GtMachineInspector.class);
             var ports = mockStatic(MultiblockWindow.class);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var loader = mockStatic(cpw.mods.fml.common.Loader.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                     when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE))) {
            access.when(StorageAccessConfig::get).thenReturn(rules);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, station.pos)).thenReturn(true);
            gt.when(() -> GtMachineInspector.liveFluidHatch(mc.theWorld, station, bus, false)).thenReturn(true);
            ports.when(() -> MultiblockWindow.capture(mc, bus, MultiblockTransfers.Port.OUTPUT_HATCH,
                    List.of(station))).thenReturn(port);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.preferSafeContainer(eq(mc), any(), any(), any(), eq(tank),
                    eq(true), anyInt(), eq(true))).thenReturn(new FluidGuiHelper.DrainFit(window.getSlot(9), filled, 1000, 1));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenAnswer(call -> {
                cell.fill(bag.getItemStack(), backing.getFluid(), true);
                backing.setFluid(DirectFluidInputTest.fluid(1000));
                tank.setValue(backing.getFluid(), false, false);
                gt.when(() -> GtMachineInspector.isMachineActive(controller)).thenReturn(true);
                return true;
            });
            var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
            if (timing.equals("before") || timing.equals("invalid"))
                gt.when(() -> GtMachineInspector.isMachineActive(controller)).thenReturn(true);
            if (timing.equals("invalid"))
                gt.when(() -> GtMachineInspector.liveFluidHatch(mc.theWorld, station, bus, false)).thenReturn(false);
            var status = IExecutionStep.Status.RUNNING;
            for (int i = 0; i < 35 && status == IExecutionStep.Status.RUNNING; i++) {
                status = action.tick(mc);
                if (timing.equals("picked") && id == 1)
                    gt.when(() -> GtMachineInspector.isMachineActive(controller)).thenReturn(true);
                if (receipts.unsettled()) {
                    receipts.confirmed(link, 7, id, true);
                    assertEquals(CONFIRMED, receipts.poll(link, window, 7));
                    receipts.reset();
                }
            }
            assertEquals(IExecutionStep.Status.FAILED, status, action::getFailureReason);
            assertEquals(!timing.equals("invalid"), action.occupiedBeforeLoad(), action::getFailureReason);
            assertFalse(action.hasPendingTransfer());
            assertNull(bag.getItemStack());
            assertEquals(timing.equals("during") ? 1 : 0, MachineTransfer.carried(bag, filled));
            assertEquals(0, run.collectedOutput);
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(timing.equals("during") ? 1 : 0));
        }
    }

    private void refillDuringShift() {
        bag.setInventorySlotContents(9, new ItemStack(item, 7));
        slot.putStack(new ItemStack(item, 2));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void busyDuringBusCleanupSettlesOnlyTheFirstStackUnlessThePortChanged(boolean valid) throws Exception {
        var run = outputRun(com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(new ItemStack(item)), null);
        var station = run.assignedStation;
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var controller = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(0, 64, 0)).thenReturn(controller);
        when(mc.theWorld.getTileEntity(1, 64, 0)).thenReturn(tile);
        var rules = mock(StorageAccessConfig.class);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
        for (int i = 0; i < 4; i++) window.getSlot(i).putStack(new ItemStack(item, 64));
        ChestWindowSync.applied(window, 7, window.inventorySlots.size());
        var port = mock(MultiblockWindow.class);
        when(port.valid(mc)).thenReturn(true);
        var target = ActiveMachineRun.class.getDeclaredField("orderTarget");
        target.setAccessible(true);
        target.set(run, run.stage.recipe.primaryOutput);
        try (var access = mockStatic(StorageAccessConfig.class);
             var readings = mockConstruction(StationRead.class, (read, context) ->
                     when(read.stock()).thenReturn(new com.gtnhrts.world.WorkshopObservations.Contents("MTEGUI",
                             System.currentTimeMillis(), List.of(new com.gtnhrts.world.MachineReading.Content(
                                     run.stage.recipe.primaryOutput, 256, null)), true, null)));
             var gt = mockStatic(GtMachineInspector.class);
             var ports = mockStatic(MultiblockWindow.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                     when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE))) {
            access.when(StorageAccessConfig::get).thenReturn(rules);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, station.pos)).thenReturn(true);
            gt.when(() -> GtMachineInspector.confirmedStructure(eq(mc.theWorld), eq(station.pos), anyLong()))
                    .thenReturn(true);
            gt.when(() -> GtMachineInspector.liveItemBus(mc.theWorld, station, bus, false)).thenReturn(true);
            gt.when(() -> GtMachineInspector.inspectSlotLayout(tile))
                    .thenReturn(new GtMachineInspector.SlotLayout(0, 0, 0, 4, -1, -1));
            ports.when(() -> MultiblockWindow.capture(mc, bus, MultiblockTransfers.Port.OUTPUT_BUS,
                    List.of(station))).thenReturn(port);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(window);
            var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
            for (int i = 0; i < 15 && id == 0; i++)
                assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc), action.getFailureReason());
            assertEquals(1, id);
            assertTrue(action.hasPendingTransfer());
            receipts.confirmed(link, 7, id, true);
            assertEquals(CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
            gt.when(() -> GtMachineInspector.isMachineActive(controller)).thenReturn(true);
            run.updateActivity(mc, 12);
            if (!valid) {
                when(port.valid(mc)).thenReturn(false);
                assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
                assertFalse(action.occupiedBeforeLoad());
                return;
            }
            var status = IExecutionStep.Status.RUNNING;
            for (int i = 0; i < 15 && status == IExecutionStep.Status.RUNNING; i++) status = action.tick(mc);
            assertEquals(IExecutionStep.Status.FAILED, status);
            assertTrue(action.occupiedBeforeLoad());
            assertFalse(action.hasPendingTransfer());
            assertFalse(action.getFailureReason().contains("@null"));
            assertEquals(1, id);
            assertEquals(64, MachineTransfer.carried(bag, new ItemStack(item)));
            var previous = ActiveMachineRun.class.getDeclaredField("previousTargetGained");
            previous.setAccessible(true);
            assertEquals(64, previous.getInt(run));
            for (int i = 1; i < 4; i++) assertEquals(64, window.getSlot(i).getStack().stackSize);
            assertEquals(0, run.collectedOutput);
            assertFalse(run.outputBoxesChecked);
            assertFalse(run.loadedOnce);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"gold", "sodium", "quicklime"})
    void singleMachineByproductGetsLiveShiftReceipt(String dust) throws Exception {
        var key = ItemKey.of("test:dust_" + dust);
        var main = dust.equals("quicklime") ? ItemKey.fluid("water") : ItemKey.of("test:main");
        var action = new MachineProcessAction(outputRun(main, key), MachineProcessAction.Mode.FULL, false, Map.of());
        var take = MachineProcessAction.class.getDeclaredMethod("beginTake", Minecraft.class,
                net.minecraft.inventory.Container.class, Slot.class, Kind.class, ItemKey.class);
        take.setAccessible(true);
        bag.setInventorySlotContents(9, new ItemStack(item, 4));
        slot.putStack(new ItemStack(item, 2));
        try (var safety = mockStatic(HotItemSafetyHelper.class)) {
            take.invoke(action, mc, window, slot, Kind.OUTPUT, key);
        }
        refillDuringShift();
        assertEquals(RESYNCED, resync());
        var field = MachineProcessAction.class.getDeclaredField("solid");
        field.setAccessible(true);
        var receipt = (Solid) field.get(action);
        receipt.accepted();
        assertEquals(3, receipt.received(bag, slot));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyPrivateBusCreditsConcurrentExtraBeyondOriginalQuota(boolean shared) throws Exception {
        var run = outputRun(ItemKey.of("test:main"), null);
        if (shared) run.sharedOutputPorts.add(bus);
        var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.FULL);
        var port = mock(MultiblockWindow.class);
        when(port.port()).thenReturn(MultiblockTransfers.Port.OUTPUT_BUS);
        when(port.container()).thenReturn(window);
        var type = MultiblockProcessAction.class;
        for (var entry : Map.of("window", port, "activeHatchPos", bus).entrySet()) {
            var field = type.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(action, entry.getValue());
        }
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        slots.machineOutputSlots.clear();
        slots.machineOutputSlots.add(slot);
        bag.setInventorySlotContents(9, new ItemStack(item, 4));
        slot.putStack(new ItemStack(item, 2));
        try (var access = mockStatic(StorageAccessConfig.class)) {
            access.when(StorageAccessConfig::get).thenReturn(mock(StorageAccessConfig.class));
            var take = type.getDeclaredMethod("beginBusPickup", Minecraft.class, ContainerSlotAdapter.class,
                    Slot.class, Slot.class, int.class);
            take.setAccessible(true);
            take.invoke(action, mc, slots, slot, window.getSlot(9), 2);
            refillDuringShift();
            assertEquals(shared ? REJECTED : RESYNCED, resync());
            if (!shared) {
                var advance = type.getDeclaredMethod("advanceBusClicks", Minecraft.class,
                        net.minecraft.inventory.Container.class, ContainerSlotAdapter.class);
                advance.setAccessible(true);
                advance.invoke(action, mc, window, slots);
                var confirm = type.getDeclaredMethod("confirmBusTransfer", Minecraft.class, ContainerSlotAdapter.class);
                confirm.setAccessible(true);
                confirm.invoke(action, mc, slots);
            }
            assertEquals(shared ? 0 : 3, run.collectedOutput);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyMachineMayReplaceConsumptionBetweenPickupAndTopOff(boolean busInput) {
        var source = window.getSlot(9);
        source.putStack(new ItemStack(item, 64));
        slot.putStack(new ItemStack(item, 20));
        int cooldown = com.gtnhrts.RtsConfig.clickCooldownTicks;
        try {
            com.gtnhrts.RtsConfig.clickCooldownTicks = 2;
            if (busInput) clicks.enqueueBusInput(window, source, slot, 44);
            else clicks.enqueueMachineInput(window, source, slot, 44);
            for (int i = 0; i < 10 && !clicks.isIdle(); i++) {
                if (!clicks.tick(mc)) continue;
                receipts.confirmed(link, 7, id, true);
                assertEquals(CONFIRMED, receipts.poll(link, window, 7));
                receipts.reset();
                if (id == 1) {
                    assertEquals(64, bag.getItemStack().stackSize);
                    slot.getStack().stackSize -= 6;
                }
            }
            assertEquals(busInput, clicks.inputDrift());
            assertEquals(busInput ? 0 : 64, clicks.topUpLimit());
            assertEquals(busInput ? 0 : 6, clicks.extraInput());
            if (busInput) {
                assertEquals(1, id);
                assertEquals(14, slot.getStack().stackSize);
                assertEquals(64, bag.getItemStack().stackSize);
                assertFalse(clicks.returnInput(mc, window, source));
            } else {
                assertEquals(3, id);
                assertEquals(64, slot.getStack().stackSize);
            }
            assertEquals(busInput ? 64 : 14, source.getStack().stackSize);
            assertNull(bag.getItemStack());
        } finally {
            com.gtnhrts.RtsConfig.clickCooldownTicks = cooldown;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"sorted", "ateOld", "late", "consumed", "shared", "sharedMovedSource", "sharedMoreOnBus", "unchanged", "movedSource", "moreOnBus", "limit"})
    void busTopUpAfterSortingUsesOnlyTheUnspentQuota(String scenario) throws Exception {
        var rubber = new ItemStack(item, 64);
        var tin = new ItemStack(new Item(), 64, 1);
        var key = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(rubber);
        var wire = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(tin);
        var station = WorldStation.gtMultiblock(new BlockPos3(0, 64, 0), "gt.recipe.alloysmelter",
                "Steam alloy smelter", 1, 1, 0, false, List.of(), List.of(bus), List.of(), List.of(), List.of());
        var recipe = new RecipeStep("cable", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(com.gtnhrts.production.recipe.IngredientSpec.consumed(wire, 1),
                        com.gtnhrts.production.recipe.IngredientSpec.consumed(key, 2)), List.of(), false,
                ItemKey.of("test:cable"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 128, 128,
                Map.of(key, 256, wire, 128), List.of()), 0);
        run.outputBoxesChecked = true;
        run.remainingItemsToLoad.put(wire, 0);
        run.remainingItemsToLoad.put(key, 128);
        run.loadedBusItems.put(bus, Map.of(key, 128, wire, 128));
        window.getSlot(0).putStack(tin.copy());
        window.getSlot(1).putStack(tin.copy());
        window.getSlot(1).getStack().stackSize = 56;
        window.getSlot(2).putStack(new ItemStack(item, 48));
        window.getSlot(3).putStack(rubber.copy());
        for (int i = 20; i <= 22; i++) window.getSlot(i).putStack(rubber.copy());
        var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var port = mock(MultiblockWindow.class);
        when(port.port()).thenReturn(MultiblockTransfers.Port.INPUT_BUS);
        when(port.container()).thenReturn(window);
        when(port.tile()).thenReturn(tile);
        when(port.valid(mc)).thenReturn(true);
        when(port.ownerActive(mc)).thenReturn(true);
        ChestWindowSync.applied(window, 7, window.inventorySlots.size());
        for (var entry : Map.of("window", port, "activeHatchPos", bus, "phase", "IN_INPUT_BUS").entrySet()) {
            var field = MultiblockProcessAction.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(action, field.getType().isEnum() ? java.util.Arrays.stream(field.getType().getEnumConstants())
                    .filter(v -> v.toString().equals(entry.getValue())).findFirst().orElseThrow() : entry.getValue());
        }
        var rules = mock(StorageAccessConfig.class);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        when(rules.otherBindingCount(station.pos, bus)).thenReturn(scenario.startsWith("shared") ? 1 : 0);
        try (var access = mockStatic(StorageAccessConfig.class); var gt = mockStatic(GtMachineInspector.class)) {
            access.when(StorageAccessConfig::get).thenReturn(rules);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, station.pos)).thenReturn(true);
            gt.when(() -> GtMachineInspector.inspectSlotLayout(tile))
                    .thenReturn(new GtMachineInspector.SlotLayout(0, 4, 4, 0, -1, -1));
            boolean retryNoOp = scenario.equals("unchanged");
            boolean retry = scenario.equals("sorted") || scenario.equals("shared") || scenario.equals("ateOld") || retryNoOp;
            int attempts = scenario.equals("limit") ? 4 : retry ? 2 : 1;
            for (int i = 1; i <= attempts; i++) {
                // No-op: the same slot is still the only gap. Sorting moves that gap to the other slot.
                int dst = retryNoOp || i % 2 == 1 ? 2 : 3;
                assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
                assertEquals(3 * i, id);
                assertEquals(48, window.getSlot(20).getStack().stackSize);
                assertEquals(64, window.getSlot(dst).getStack().stackSize);
                for (short tx = (short) (id - 2); tx <= id; tx++) receipts.confirmed(link, 7, tx, true);
                assertEquals(CONFIRMED, receipts.poll(link, window, 7));
                receipts.reset();
                if (retry && i == 2) {
                    action.tick(mc);
                    break;
                }
                window.getSlot(scenario.equals("unchanged") ? dst : 5 - dst).getStack().stackSize = 48;
                if (!scenario.equals("consumed")) {
                    window.getSlot(20).getStack().stackSize = 64;
                    if (scenario.equals("movedSource") || scenario.equals("sharedMovedSource")) {
                        window.getSlot(20).getStack().stackSize = 48;
                        window.getSlot(23).putStack(new ItemStack(item, 16));
                    }
                    if (scenario.equals("moreOnBus") || scenario.equals("sharedMoreOnBus")) window.getSlot(3).getStack().stackSize++;
                    if (scenario.equals("ateOld")) window.getSlot(2).getStack().stackSize -= 8;
                    for (int wait = 1; wait < MultiblockTransfers.WAIT_TICKS; wait++) action.tick(mc);
                    assertEquals(128, run.remainingItemsToLoad.get(key));
                    assertEquals(3 * i, id);
                    if (scenario.equals("late")) window.getSlot(20).getStack().stackSize = 48;
                    if (List.of("sharedMovedSource", "sharedMoreOnBus", "movedSource", "moreOnBus").contains(scenario) || i == 4) {
                        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
                        assertEquals(128, run.remainingItemsToLoad.get(key));
                        assertEquals(3 * i, id);
                        return;
                    }
                }
                action.tick(mc);
            }
            assertEquals(112, run.remainingItemsToLoad.get(key));
            assertEquals(176, MachineTransfer.carried(bag, rubber));
            assertEquals(scenario.equals("ateOld") ? 120 : retry ? 128 : 112, run.loadedBusItems.get(bus).get(key));
            assertEquals(120, run.loadedBusItems.get(bus).get(wire));
            assertNull(bag.getItemStack());
            assertEquals(3 * attempts, id);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void inputBusSettlesTheActualTopOffAndDebitsTheOrderOnce(boolean lostSlots) throws Exception {
        var source = window.getSlot(lostSlots ? window.inventorySlots.size() - 1 : 9);
        if (lostSlots) {
            slot.slotNumber = window.inventorySlots.size();
            window.inventorySlots.add(slot);
        }
        source.putStack(new ItemStack(item, 64));
        slot.putStack(new ItemStack(item, 20));
        var key = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(source.getStack());
        var station = WorldStation.gtMultiblock(new BlockPos3(0, 64, 0), "gt.recipe.centrifuge",
                "Centrifuge", 3, 1, 0, false, List.of(), List.of(bus), List.of(), List.of(), List.of());
        var recipe = new RecipeStep("spin", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 1,
                List.of(com.gtnhrts.production.recipe.IngredientSpec.consumed(key, 1)), List.of(), false,
                ItemKey.of("test:main"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 100, 100,
                Map.of(key, 100), List.of()), 0);
        run.remainingItemsToLoad.put(key, 80);
        run.loadedBusItems.put(bus, Map.of(key, 20));
        var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.FULL);
        var port = mock(MultiblockWindow.class);
        when(port.port()).thenReturn(MultiblockTransfers.Port.INPUT_BUS);
        when(port.container()).thenReturn(window);
        var type = MultiblockProcessAction.class;
        for (var entry : Map.of("window", port, "activeHatchPos", bus).entrySet()) {
            var field = type.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(action, entry.getValue());
        }
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        slots.machineInputSlots.clear();
        slots.machineInputSlots.add(slot);
        var begin = type.getDeclaredMethod("beginBusTransfer", Minecraft.class, ContainerSlotAdapter.class,
                ItemKey.class, Slot.class, Slot.class, int.class, boolean.class);
        begin.setAccessible(true);
        begin.invoke(action, mc, slots, key, source, slot, 44, true);
        var field = type.getDeclaredField("clicker");
        field.setAccessible(true);
        var driver = (GuiClickDriver) field.get(action);
        driver.enqueueBusInput(window, source, slot, 44);
        var advance = type.getDeclaredMethod("advanceBusClicks", Minecraft.class,
                net.minecraft.inventory.Container.class, ContainerSlotAdapter.class);
        advance.setAccessible(true);
        if (lostSlots) {
            bag.setItemStack(source.getStack());
            source.putStack(null);
            window.inventorySlots.remove(slot.slotNumber);
            window.inventorySlots.remove(source.slotNumber);
            driver.setCooldown(1);
            for (int t = 0; t < 8 && id == 0; t++) advance.invoke(action, mc, window, slots);
            assertEquals(1, id);
            receipts.confirmed(link, 7, id, true);
            assertEquals(CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
            for (int t = 0; t < 8 && driver.inputDrift(); t++) advance.invoke(action, mc, window, slots);
            assertFalse(driver.inputDrift());
            assertNull(bag.getItemStack());
            assertEquals(64, MachineTransfer.carried(bag, new ItemStack(item)));
            assertEquals(20, slot.getStack().stackSize);
            assertEquals(80, run.remainingItemsToLoad.get(key));
            assertEquals(1, id);
            return;
        }
        advance.invoke(action, mc, window, slots);
        assertEquals(3, id);
        for (short tx = 1; tx <= id; tx++) receipts.confirmed(link, 7, tx, true);
        assertEquals(CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        assertEquals(64, driver.topUpLimit());
        assertEquals(20, source.getStack().stackSize);
        source.getStack().stackSize = 14;
        advance.invoke(action, mc, window, slots);
        var confirm = type.getDeclaredMethod("confirmBusTransfer", Minecraft.class, ContainerSlotAdapter.class);
        confirm.setAccessible(true);
        confirm.invoke(action, mc, slots);
        assertEquals(30, run.remainingItemsToLoad.get(key));
        assertEquals(64, slot.getStack().stackSize);
        assertNull(bag.getItemStack());
        assertEquals(3, id);
    }

    @Test void privateBusByproductUsesTheResyncedCountInsteadOfThePredictedDebit() {
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        bag.setInventorySlotContents(9, new ItemStack(item, 4));
        slot.putStack(new ItemStack(item, 2));
        var pickup = new AdjacentOutput.Pickup(window, bus, ItemKey.of("test:byproduct"),
                slot, List.of(slot), slots.playerSlots, 2, bag);
        pickup.output = OutputPickup.shiftPrivate(clicks, window, slot);
        pickup.balance.dispatch(mc, clicks, false);
        refillDuringShift();
        assertEquals(RESYNCED, resync());
        assertEquals(3, pickup.received(window, bus, List.of(slot), bag));
        window.windowId++;
        assertEquals(-1, pickup.received(window, bus, List.of(slot), bag));
    }

    private Solid shiftFrames() {
        bag.setInventorySlotContents(9, new ItemStack(item, 4));
        slot.putStack(new ItemStack(item, 2));
        var take = new Solid(bag, Kind.OUTPUT, slot, slot.getStack(), null, 2, 0);
        take.output = new ClickPrediction.MachineOutput(11 - 4);
        clicks.enqueueOutputPickup(window, 0, take.output);
        take.dispatch(mc, window, clicks);
        assertNull(slot.getStack());
        assertEquals(6, bag.mainInventory[9].stackSize);
        bag.setInventorySlotContents(9, new ItemStack(item, 7));
        return take;
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 4})
    void onlyTheThreeFramesActuallyReceivedCountTowardEleven(int refilled) {
        var take = shiftFrames();
        if (refilled > 0) slot.putStack(new ItemStack(item, refilled));
        assertEquals(RESYNCED, resync());
        assertEquals(0, take.received(bag, slot));
        take.accepted();
        assertEquals(3, take.received(bag, slot));
        assertEquals(refilled, MachineTransfer.count(slot.getStack(), take.sample));
        assertNull(bag.getItemStack());
    }

    @ParameterizedTest @ValueSource(ints = {1, 32, 64})
    void fullStackCanRefillEvenWhenInventoryOnlyAcceptsPart(int space) {
        slot.putStack(new ItemStack(item, 64));
        for (int i = 0; i < 36; i++) bag.setInventorySlotContents(i, new ItemStack(item, 64));
        bag.setInventorySlotContents(9, space == 64 ? null : new ItemStack(item, 64 - space));
        var take = new Solid(bag, Kind.OUTPUT, slot, slot.getStack(), null, 64, 0);
        take.output = OutputPickup.shiftPrivate(clicks, window, slot);
        take.dispatch(mc, window, clicks);
        slot.putStack(new ItemStack(item, Math.min(64, 64 - space + 2)));
        assertEquals(RESYNCED, resync());
        take.accepted();
        assertEquals(space, take.received(bag, slot));
    }

    @Test void reopenedOutputCreditsInventoryEvenWhenTheSameSlotHasRefilled() {
        var take = shiftFrames();
        slot.putStack(new ItemStack(item, 6));
        assertEquals(3, take.receivedOnReopen(bag, slot));
        bag.setItemStack(new ItemStack(item));
        assertEquals(0, take.receivedOnReopen(bag, slot));
        bag.setItemStack(null);
        tag(slot.getStack());
        assertEquals(0, take.receivedOnReopen(bag, slot));
    }

    @ParameterizedTest @ValueSource(strings = {"limit", "tag", "item", "slot", "cursor"})
    void cannotCreditAnUnexplainedRefill(String change) {
        var take = shiftFrames();
        slot.putStack(new ItemStack(item, 4));
        switch (change) {
            case "limit" -> bag.mainInventory[9].stackSize = 12;
            case "tag" -> tag(slot.getStack());
            case "item" -> slot.putStack(new ItemStack(new Item()));
            case "slot" -> window.inventorySlots.set(0, new Slot(machine, 0, 0, 0));
            case "cursor" -> bag.setItemStack(new ItemStack(item));
        }
        assertEquals(REJECTED, resync());
        assertEquals(0, take.output.received());
        assertEquals(0, take.received(bag, slot));
    }

    private Solid deposit(Kind kind, boolean split) {
        bag.setItemStack(new ItemStack(item, 44));
        var move = new Solid(bag, kind, slot, bag.getItemStack(), null, 44, 0);
        if (split) clicks.enqueueRightClick(window, 0);
        else clicks.enqueueLeftClick(window, 0);
        move.dispatch(mc, window, clicks);
        assertEquals(split ? 1 : 44, slot.getStack().stackSize);
        return move;
    }

    @ParameterizedTest @ValueSource(ints = {0, 43, 44})
    void inputCanBeConsumedBetweenDepositAndServerSnapshot(int remaining) {
        var move = deposit(Kind.INPUT, false);
        slot.putStack(remaining == 0 ? null : new ItemStack(item, remaining));
        assertEquals(RESYNCED, resync());
        move.accepted();
        assertEquals(44, move.received(bag, slot));
        assertNull(bag.getItemStack());
    }

    @Test void splitDepositRequiresThePredictedRemainderOnTheCursor() {
        var move = deposit(Kind.INPUT, true);
        slot.putStack(null);
        assertEquals(RESYNCED, resync());
        move.accepted();
        assertEquals(1, move.received(bag, slot));
        assertEquals(43, bag.getItemStack().stackSize);
    }

    @ParameterizedTest @ValueSource(strings = {"tool", "fuel", "gain", "tag", "item", "slot", "player", "cursor", "split"})
    void consumptionDoesNotExcuseAnyOtherMismatch(String change) {
        Kind kind = change.equals("tool") ? Kind.TOOL_IN : change.equals("fuel") ? Kind.FUEL : Kind.INPUT;
        deposit(kind, change.equals("split"));
        slot.putStack(new ItemStack(item, 43));
        switch (change) {
            case "gain" -> slot.getStack().stackSize = 45;
            case "tag" -> tag(slot.getStack());
            case "item" -> slot.putStack(new ItemStack(new Item()));
            case "slot" -> window.inventorySlots.set(0, new Slot(machine, 0, 0, 0));
            case "player" -> bag.setInventorySlotContents(9, new ItemStack(item));
            case "cursor" -> bag.setItemStack(new ItemStack(new Item()));
            case "split" -> {
                slot.putStack(null);
                bag.setInventorySlotContents(9, bag.getItemStack());
                bag.setItemStack(null);
            }
        }
        assertEquals(REJECTED, resync());
    }

    private CursorReturn recovery(Solid move) {
        assertEquals(REJECTED, resync());
        var result = move.recoverCursor(mc, window, clicks, () -> true, amount -> settled = amount);
        receipts.reset();
        return result;
    }

    private void finishReturn(CursorReturn recovery) {
        assertNotNull(recovery);
        for (int tick = 0; tick < 40; tick++) {
            assertEquals(-1, settled, "nothing credited before the last server reply");
            short before = id;
            if (recovery.tick(mc)) {
                assertNull(bag.getItemStack());
                return;
            }
            if (id == before) continue;
            assertFalse(recovery.tick(mc));
            assertEquals(before + 1, id, "no second click during pending placement");
            assertEquals(-1, settled);
            receipts.confirmed(link, 7, id, true);
            assertEquals(CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
        }
        fail("cursor return did not finish");
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 17, 43})
    void countOnlyActualInputAndKeepTheRestAvailable(int accepted) {
        var move = deposit(Kind.INPUT, false);
        slot.putStack(accepted == 0 ? null : new ItemStack(item, accepted));
        bag.setItemStack(new ItemStack(item, 44 - accepted));
        finishReturn(recovery(move));
        assertEquals(accepted, settled);
        assertEquals(44 - accepted, bag.mainInventory[9].stackSize);
        assertEquals(accepted, MachineTransfer.count(slot.getStack(), move.sample));
    }

    @Test void acknowledgedPickupCanStillBeCorrectedBeforeDelivery() {
        bag.mainInventory[11] = new ItemStack(item, 4);
        var move = new Solid(bag, Kind.INPUT, slot, bag.mainInventory[11], null, 4, 0);
        clicks.enqueueMoveExact(window, window.getSlot(11), slot, 4);
        move.dispatch(mc, window, clicks);
        receipts.confirmed(link, 7, id, true);
        assertEquals(CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        move.accepted();
        // Server corrects the bag layout immediately after PICKUP.
        bag.getItemStack().stackSize = 3;
        bag.mainInventory[12] = new ItemStack(item);
        assertThrows(ClickReceipts.Hold.class, () -> move.dispatch(mc, window, clicks));
        finishReturn(move.recoverCursor(mc, window, clicks, () -> true, amount -> settled = amount));
        assertEquals(0, settled);
        assertEquals(4, bag.mainInventory[12].stackSize);
        assertNull(slot.getStack());
        assertTrue(clicks.isIdle());
        assertEquals(2, id);
    }

    @Test void aLocalPlacementWithNoReplyCannotResumeTheJob() {
        var move = deposit(Kind.INPUT, false);
        slot.putStack(null);
        bag.setItemStack(new ItemStack(item, 44));
        var repair = recovery(move);
        assertNotNull(repair);
        assertFalse(repair.tick(mc));
        assertNull(bag.getItemStack());
        receipts.reset(); // lost connection before the server confirmed placement
        assertThrows(ClickReceipts.Hold.class, () -> repair.tick(mc));
        assertEquals(-1, settled);
        assertEquals(2, id);
    }

    @Test void collectOnlyOnceWhenSomeFramesAreInTheBagAndSomeOnTheCursor() {
        var move = shiftFrames();
        bag.mainInventory[9].stackSize = 5; // 4 from previous visits and one already received
        bag.setItemStack(new ItemStack(item, 1));
        finishReturn(recovery(move));
        assertEquals(2, settled);
        assertEquals(6, bag.mainInventory[9].stackSize);
        assertEquals(2, id);
        assertNull(slot.getStack());
    }

    @Test void automergeBeforeUsingAnEmptySlotAndNeverTouchHotbarOrDifferentTags() {
        bag.mainInventory[1] = new ItemStack(item, 4);
        bag.mainInventory[10] = new ItemStack(item, 10);
        tag(bag.mainInventory[10]);
        bag.mainInventory[11] = new ItemStack(item, 62);
        bag.mainInventory[35] = new ItemStack(item, 63);
        var move = deposit(Kind.INPUT, false);
        slot.putStack(new ItemStack(item, 37));
        bag.setItemStack(new ItemStack(item, 7));
        finishReturn(recovery(move));
        assertEquals(37, settled);
        assertEquals(4, bag.mainInventory[1].stackSize);
        assertEquals(4, bag.mainInventory[9].stackSize);
        assertEquals(10, bag.mainInventory[10].stackSize);
        assertEquals(64, bag.mainInventory[11].stackSize);
        assertEquals(64, bag.mainInventory[35].stackSize);
        assertEquals(4, id);
    }

    @Test void nowhereToPutTheRestDoesNotSendAnyClickOrDropItems() {
        for (int i = 9; i < 36; i++) bag.mainInventory[i] = new ItemStack(item, 64);
        bag.mainInventory[10].stackSize = 63;
        var move = deposit(Kind.INPUT, false);
        slot.putStack(null);
        bag.setItemStack(new ItemStack(item, 44));
        var recovery = recovery(move);
        assertNotNull(recovery);
        assertThrows(ClickReceipts.Hold.class, () -> recovery.tick(mc));
        assertEquals(44, bag.getItemStack().stackSize);
        assertEquals(63, bag.mainInventory[10].stackSize);
        assertNull(bag.mainInventory[0]);
        assertEquals(1, id);
        assertEquals(-1, settled);
    }

    @ParameterizedTest @ValueSource(strings = {"loss", "tag", "moved", "window"})
    void doNotRecoverUnaccountedItemsOrAChangedWindow(String reason) {
        var move = deposit(Kind.INPUT, false);
        slot.putStack(new ItemStack(item, 17));
        bag.setItemStack(new ItemStack(item, 27));
        switch (reason) {
            case "loss" -> bag.getItemStack().stackSize--;
            case "tag" -> tag(bag.getItemStack());
            case "moved" -> bag.mainInventory[13] = new ItemStack(item);
        }
        var recovery = recovery(move);
        if (reason.equals("window")) {
            assertNotNull(recovery);
            player.openContainer = new ContainerChest(bag, machine);
            player.openContainer.windowId = 7;
            assertThrows(ClickReceipts.Hold.class, () -> recovery.tick(mc));
        } else assertNull(recovery);
        assertEquals(1, id);
        assertEquals(-1, settled);
    }

    private static void tag(ItemStack stack) {
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("material", "different");
    }
}
