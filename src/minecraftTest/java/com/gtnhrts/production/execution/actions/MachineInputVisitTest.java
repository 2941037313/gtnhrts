package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import net.minecraftforge.fluids.FluidTank;
import static com.gtnhrts.production.execution.actions.DirectFluidInputTest.fluid;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.navigation.NavigationEngine;
import cpw.mods.fml.common.gameevent.TickEvent;
import com.gtnhrts.production.execution.actions.MachineProcessAction.Mode;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.window.IntegratedMachineSync;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.ItemModelOrder;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MachineInputVisitTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final BlockPos3 pos = new BlockPos3(1220, 106, -45);
    private final WorldStation station = WorldStation.gtMachine(pos, "gt.recipe.lathe", "Lathe", 1, 0, -1);
    private final ItemStack ingots = new ItemStack(new Item(), 44);
    private final ItemKey key = ItemKeyAdapter.fromStack(ingots);
    private final TileEntity host = mock(TileEntity.class, withSettings().extraInterfaces(IGregTechTileEntity.class));
    private final InventoryBasic machine = new InventoryBasic("lathe", false, 2);
    private boolean allowed;
    private final Container window = new Container() {
        {
            addSlotToContainer(new Slot(machine, 0, 0, 0) {
                @Override public boolean isItemValid(ItemStack stack) { return allowed; }
            });
            addSlotToContainer(new Slot(machine, 1, 0, 0));
            for (int n = 0; n < 36; n++) addSlotToContainer(new Slot(bag, n, 0, 0));
        }
        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        @Override public ItemStack transferStackInSlot(EntityPlayer player, int index) {
            if ((index != 0 && index != 1) || !getSlot(index).getHasStack()) return null;
            var output = getSlot(index).getStack();
            var before = output.copy();
            if (!mergeItemStack(output, 2, inventorySlots.size(), false)) return null;
            if (output.stackSize == 0) getSlot(index).putStack(null);
            return before;
        }
    };
    private final MockedStatic<Loader> loader = mockStatic(Loader.class);
    private final MockedStatic<StorageAccessConfig> access = mockStatic(StorageAccessConfig.class);
    private final MockedStatic<GtMachineInspector> gt = mockStatic(GtMachineInspector.class);
    private final StorageAccessConfig rules = mock(StorageAccessConfig.class);

    @BeforeEach void openWindow() {
        access.when(StorageAccessConfig::get).thenReturn(rules);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 1, 1, 1, -1, -1));
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(host);
        mc.thePlayer = player;
        when(mc.getNetHandler()).thenReturn(link);
        player.inventory = bag;
        player.openContainer = window;
        window.windowId = 5;
        bag.setInventorySlotContents(10, ingots);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player)))
                .thenAnswer(call -> window.slotClick(call.getArgument(1), call.getArgument(2), call.getArgument(3), player));
    }

    @AfterEach void closeWindow() {
        gt.close();
        access.close();
        loader.close();
    }

    private void captureShift() {
        var receipts = ClickReceipts.live();
        receipts.reset();
        ClickReceipts.enterDispatch();
        when(mc.playerController.windowClick(eq(5), anyInt(), eq(0), eq(1), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1);
            var result = window.slotClick(slot, 0, 1, player);
            receipts.sent(link, 5, slot, 0, 1, (short) 1);
            return result;
        });
    }

    private void resync(int gain) {
        var receipts = ClickReceipts.live();
        receipts.confirmed(link, 5, (short) 1, false);
        assertNotNull(bag.mainInventory[0]);
        if (gain == 0) bag.setInventorySlotContents(0, null);
        else bag.mainInventory[0].stackSize = gain;
        receipts.windowApplied(link, window, 5);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.RESYNCED, receipts.poll(link, window, 5));
    }

    @ParameterizedTest @ValueSource(ints = {0, 31, 32})
    void recoverySettlesOnlySandActuallyReturnedAfterMachineConsumption(int gain) throws Exception {
        try (var registry = mockStatic(StationRegistry.class)) {
            var action = recovery(registry);
            machine.setInventorySlotContents(0, new ItemStack(new Item(), 32));
            captureShift();
            try {
                assertEquals(RUNNING, action.tick(mc));
                resync(gain);
            } finally {
                ClickReceipts.leaveDispatch();
                ClickReceipts.live().reset();
            }
            var status = RUNNING;
            for (int t = 0; t < 25 && status == RUNNING; t++) status = action.tick(mc);
            assertEquals(DONE, status, action::getFailureReason);
            assertEquals(gain, action.getItemsExtracted());
            assertTrue(action.getFailureReason().isEmpty());
            verify(player).closeScreen();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void recoverySettlesConsumedSteelOnlyWithAnObservedEmptyInput(boolean observed) throws Exception {
        try (var registry = mockStatic(StationRegistry.class);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            var balance = new com.gtnhrts.production.execution.JobRecoveryManager.FluidBalance(
                    pos, pos, station.metaTileId, "molten.steel", 0, 720, 432);
            var action = recovery(registry).withBalances(List.of(balance));
            var tank = new FluidSlotSyncHandler(new FluidTank(8000)).canFillSlot(true).canDrainSlot(true);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(observed ? List.of(tank) : List.of());
            var status = RUNNING;
            for (int t = 0; t < 30 && status == RUNNING; t++) status = action.tick(mc);
            if (observed) {
                assertEquals(DONE, status, action::getFailureReason);
                assertFalse(action.takeBalanceUpdate().get(0).pending());
                assertEquals(0, action.getItemsExtracted());
            } else {
                assertEquals(FAILED, status);
                assertNull(action.takeBalanceUpdate());
            }
        }
    }

    private MachineRecoveryHarvestAction recovery(MockedStatic<StationRegistry> registry) throws Exception {
        var stations = mock(StationRegistry.class);
        registry.when(StationRegistry::get).thenReturn(stations);
        when(stations.getRecoveryStation(pos)).thenReturn(station);
        var action = new MachineRecoveryHarvestAction(List.of(pos), true);
        for (var pair : Map.<String, Object>of("phase", "CLEAN_OPEN_GUI", "currentPos", pos,
                "currentStation", station, "recoveryWindow", window, "recoveryWindowId", 5, "openTicks", 10,
                "recoveryTile", host, "recoveryConnection", link, "targetIdx", 1).entrySet()) {
            var field = MachineRecoveryHarvestAction.class.getDeclaredField(pair.getKey());
            field.setAccessible(true);
            field.set(action, field.getType().isEnum() ? Arrays.stream(field.getType().getEnumConstants())
                    .filter(v -> v.toString().equals(pair.getValue())).findFirst().orElseThrow() : pair.getValue());
        }
        return action;
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unblockingFullOutputWaitsForRestartBeforeTakingInputs(boolean restart) throws Exception {
        try (var registry = mockStatic(StationRegistry.class)) {
            var action = recovery(registry);
            machine.setInventorySlotContents(0, new ItemStack(new Item(), 32));
            machine.setInventorySlotContents(1, new ItemStack(new Item(), 64));
            assertEquals(RUNNING, action.tick(mc));
            assertNull(machine.getStackInSlot(1));
            for (int i = 0; i < 5; i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(32, machine.getStackInSlot(0).stackSize);
            if (restart) {
                machine.getStackInSlot(0).stackSize--;
                gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
            }
            for (int i = 0; i < 10; i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(restart ? 64 : 96, action.getItemsExtracted());
            if (restart) assertEquals(31, machine.getStackInSlot(0).stackSize);
            else assertNull(machine.getStackInSlot(0));
        }
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"RESIDUE,31", "RESIDUE,0", "OVEN_FILLED,33", "OUTPUT,33"})
    void privateMachineShiftSettlesActualReceipt(MachineTransfer.Kind kind, int gain) throws Exception {
        var action = visit(run(1), Mode.FULL);
        int slot = kind == MachineTransfer.Kind.RESIDUE ? 0 : 1;
        machine.setInventorySlotContents(slot, new ItemStack(new Item(), 32));
        var begin = MachineProcessAction.class.getDeclaredMethod("beginTake", Minecraft.class, Container.class,
                Slot.class, MachineTransfer.Kind.class, ItemKey.class);
        begin.setAccessible(true);
        captureShift();
        try {
            begin.invoke(action, mc, window, window.getSlot(slot), kind, null);
            resync(gain);
            var field = MachineProcessAction.class.getDeclaredField("solid");
            field.setAccessible(true);
            var move = (MachineTransfer.Solid) field.get(action);
            move.accepted();
            assertEquals(gain, move.received(bag, window.getSlot(slot)));
            assertEquals(gain == 0, move.consumedResidue(bag, window.getSlot(slot)));
        } finally {
            ClickReceipts.leaveDispatch();
            ClickReceipts.live().reset();
        }
    }

    @Test void rejectedOutputShiftRechecksAfterResyncWithoutCreditingOrReplaying() throws Exception {
        var run = run(1);
        var action = visit(run, Mode.COLLECT_OR_TOPUP, "WAIT_AND_COLLECT");
        var item = new ItemStack(new Item());
        machine.setInventorySlotContents(1, item.copy());
        var begin = MachineProcessAction.class.getDeclaredMethod("beginTake", Minecraft.class, Container.class,
                Slot.class, MachineTransfer.Kind.class, ItemKey.class);
        begin.setAccessible(true);
        var receipts = ClickReceipts.live();
        captureShift();
        try {
            begin.invoke(action, mc, window, window.getSlot(1), MachineTransfer.Kind.OUTPUT, null);
            receipts.confirmed(link, 5, (short) 1, false);
            assertFalse(action.reselectEmptyOutput(mc));
            bag.setInventorySlotContents(0, null);
            receipts.windowApplied(link, window, 5);
            receipts.cursorApplied(link, window);
            assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 5));
            assertTrue(action.reselectEmptyOutput(mc));
            assertFalse(action.hasPendingTransfer());
            assertEquals(0, run.collectedOutput);
            verify(mc.playerController, times(1)).windowClick(eq(5), anyInt(), eq(0), eq(1), same(player));
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }

    @Test void privateIdleCleanupAcceptsOneMoreOutputProducedDuringShift() {
        var action = new IdleOutputCleanup();
        var clicks = new GuiClickDriver();
        var run = run(1);
        var slots = ContainerSlotAdapter.inspect(window, station, host);
        machine.setInventorySlotContents(1, new ItemStack(new Item(), 32));
        captureShift();
        try {
            assertEquals(RUNNING, action.tick(mc, window, slots, clicks, pos, run));
            resync(33);
        } finally {
            ClickReceipts.leaveDispatch();
            ClickReceipts.live().reset();
        }
        var status = RUNNING;
        for (int i = 0; i < 10 && status == RUNNING; i++) status = action.tick(mc, window, slots, clicks, pos, run);
        assertEquals(DONE, status, action.failure);
        assertEquals(33, bag.mainInventory[0].stackSize);
        assertFalse(action.hasPendingTransfer());
    }

    private void pollLostOutput(MachineProcessAction action, ActiveMachineRun run) throws Exception {
        var tasks = mock(TaskManager.class, CALLS_REAL_METHODS);
        var job = new ProductionJob(ProductionPlan.ok(run.stage.recipe.primaryOutput, 100,
                List.of(run.stage), Map.of(), Map.of(), null));
        var step = ProductionJob.class.getDeclaredField("activeStep");
        step.setAccessible(true);
        step.set(job, action);
        var active = TaskManager.class.getDeclaredField("activeJob");
        active.setAccessible(true);
        active.set(tasks, job);
        player.openContainer = player.inventoryContainer = mock(Container.class);
        try (var game = mockStatic(Minecraft.class);
             var log = mockStatic(com.gtnhrts.FailureLog.class);
             var nav = mockStatic(NavigationEngine.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            nav.when(NavigationEngine::get).thenReturn(mock(NavigationEngine.class, RETURNS_DEEP_STUBS));
            tasks.onClientTick(new TickEvent.ClientTickEvent(TickEvent.Phase.START));
        }
        assertFalse(ClickReceipts.live().unsettled());
        assertSame(job, active.get(tasks));
        assertSame(action, step.get(job));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rollback", "late", "partial", "accepted", "acceptedLate", "acceptedZero", "unsynced", "cursor",
            "replaced", "depleted", "decreased", "oversize", "unchanged"})
    void lostOutputWindowReconcilesOnlySyncedInventoryBeforeAnotherPickup(String scenario) throws Exception {
        var product = new Item();
        var sample = new ItemStack(product);
        var recipe = new RecipeStep("lathe", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", 1, -1, 20,
                List.of(), List.of(), false, ItemKeyAdapter.fromStack(sample), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 100, 100,
                Map.of(), List.of()), station, 0L);
        run.loadedOnce = run.outputBoxesChecked = true;
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        for (int i = 0; i < 10; i++) bag.setInventorySlotContents(i, new ItemStack(product, i == 0 ? 51 : 64));
        int original = scenario.equals("partial") || scenario.equals("decreased") ? 4 : 1;
        machine.setInventorySlotContents(1, new ItemStack(product, original));
        var begin = MachineProcessAction.class.getDeclaredMethod("beginTake", Minecraft.class, Container.class,
                Slot.class, MachineTransfer.Kind.class, ItemKey.class);
        begin.setAccessible(true);
        var receipts = ClickReceipts.live();
        captureShift();
        try {
            begin.invoke(action, mc, window, window.getSlot(1), MachineTransfer.Kind.OUTPUT, null);
            assertEquals(627 + original, MachineTransfer.carried(bag, sample));
            ClickReceipts.leaveDispatch();
            if (scenario.startsWith("accepted")) receipts.confirmed(link, 5, (short) 1, true);
            if (scenario.equals("acceptedZero") || scenario.equals("acceptedLate") || scenario.equals("rollback"))
                bag.mainInventory[0].stackSize = 51;
            try (var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                    when(walk.tick(mc)).thenReturn(DONE))) {
                pollLostOutput(action, run);
                if (scenario.equals("accepted")) {
                    assertEquals(1, run.collectedOutput);
                    assertFalse(action.hasPendingTransfer());
                    assertTrue(walks.constructed().isEmpty());
                    return;
                }
                if (scenario.startsWith("accepted")) assertEquals(RUNNING, action.tick(mc));
                assertEquals(1, walks.constructed().size());
                assertTrue(action.hasPendingTransfer());
            }
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
        var reopened = new Container() {
            {
                addSlotToContainer(new Slot(machine, 0, 0, 0));
                addSlotToContainer(new Slot(machine, 1, 0, 0));
                for (int n = 0; n < 36; n++) addSlotToContainer(new Slot(bag, n, 0, 0));
            }
            @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        };
        player.openContainer = reopened;
        reopened.windowId = 25;
        assertEquals(RUNNING, action.tick(mc));
        // The old window's prediction is still visible until the first full inventory update.
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(0, run.collectedOutput);
        bag.mainInventory[0].stackSize = 51;
        if (!scenario.equals("depleted")) machine.setInventorySlotContents(1,
                new ItemStack(scenario.equals("replaced") ? new Item() : product, switch (scenario) {
                    case "decreased" -> 3;
                    case "unchanged" -> 1;
                    default -> 45;
                }));
        if (scenario.equals("oversize")) machine.getStackInSlot(1).stackSize = 65;
        if (scenario.equals("cursor")) bag.setItemStack(new ItemStack(new Item()));
        if (!scenario.equals("unsynced")) ChestWindowSync.applied(reopened, 25, 38);
        for (int left = 39; left > 1; left--) {
            assertEquals(RUNNING, action.tick(mc));
            assertTrue(action.hasPendingTransfer());
        }
        int gain = scenario.equals("late") || scenario.equals("acceptedLate") ? 3 : scenario.equals("partial") ? 2 : 0;
        bag.mainInventory[0].stackSize += gain;
        verify(mc.playerController, times(1)).windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player));
        if (gain == 0 && !scenario.equals("rollback") && !scenario.equals("unchanged")) {
            var unresolved = action;
            assertThrows(ClickReceipts.Hold.class, () -> unresolved.tick(mc));
            assertTrue(action.hasPendingTransfer());
            assertEquals(0, run.collectedOutput);
            verifyNoMoreInteractions(mc.playerController);
            return;
        }
        assertEquals(RUNNING, action.tick(mc));
        assertNull(run.interruptedTransfer);
        assertEquals(gain, run.collectedOutput);
        verifyNoMoreInteractions(mc.playerController);
        if (gain == 0) {
            var available = machine.getStackInSlot(1).stackSize;
            when(mc.playerController.windowClick(25, 1, 0, 1, player)).thenAnswer(call -> {
                var taken = window.transferStackInSlot(player, 1);
                receipts.sent(link, 25, 1, 0, 1, (short) 2);
                return taken;
            });
            ClickReceipts.enterDispatch();
            try {
                for (int i = 0; i < 10 && !action.hasPendingTransfer(); i++) assertEquals(RUNNING, action.tick(mc));
                verify(mc.playerController).windowClick(25, 1, 0, 1, player);
                receipts.confirmed(link, 25, (short) 2, true);
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, reopened, 25));
            } finally {
                ClickReceipts.leaveDispatch();
                receipts.reset();
            }
            for (int i = 0; i < 10 && action.hasPendingTransfer(); i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(available, run.collectedOutput);
            assertEquals(627 + available, MachineTransfer.carried(bag, sample));
            verifyNoMoreInteractions(mc.playerController);
        }
    }

    private static Item filledCell(String name, int mb) {
        var liquid = mock(net.minecraftforge.fluids.FluidStack.class);
        liquid.amount = mb;
        when(liquid.getFluid()).thenReturn(new net.minecraftforge.fluids.Fluid(name));
        when(liquid.copy()).thenReturn(liquid);
        when(liquid.isFluidEqual(liquid)).thenReturn(true);
        return new DirectFluidInputTest.Cell() {
            @Override public net.minecraftforge.fluids.FluidStack getFluid(ItemStack stack) { return liquid; }
        };
    }

    @ParameterizedTest @ValueSource(ints = {5, 3})
    void electrolyzerChlorineKeepsReceiptsAcrossOffload(int batches) throws Exception {
        var carbon = new Item();
        var hydrogen = filledCell("hydrogen", 1000);
        var chlorine = filledCell("chlorine", 1000);
        var run = electrolyzer("gt_cellfl:gt.recipe.electrolyzer:59:fluid:chlorine@0", batches, "chloroform", 3,
                "chlorine", 3000, List.of(new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(new ItemStack(carbon)), 1),
                        new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(new ItemStack(hydrogen, 1, 30001)), 1)));
        int delivered = 0;
        for (int wave : batches == 5 ? new int[]{4, 1} : new int[]{3}) {
            var action = visit(run, Mode.COLLECT_OR_TOPUP);
            collectStack(action, new ItemStack(carbon, wave));
            collectStack(action, new ItemStack(hydrogen, wave, 30001));
            assertEquals(delivered, run.collectedOutput);
            collectStack(action, new ItemStack(chlorine, 3 * wave, 30023));
            delivered += 3000 * wave;
            assertEquals(delivered, run.collectedOutput);
            assertEquals(3 * wave, MachineTransfer.carried(bag, new ItemStack(chlorine, 1, 30023)));
            for (int slot = 0; slot < 3; slot++) bag.setInventorySlotContents(slot, null);
            assertEquals(0, MachineTransfer.carried(bag, new ItemStack(chlorine, 1, 30023)));
            assertEquals(delivered, run.collectedOutput);
        }
        assertTrue(run.isComplete());
        assertEquals(batches == 5 ? 15000 : 9000, run.collectedOutput);
    }

    private ActiveMachineRun electrolysis(boolean cells, int batches, List<RecipeStep.ItemAmount> extras) {
        String map = "gt.recipe.electrolyzer";
        String id = (cells ? "gt_cellfl:" : "gt:") + map + (batches == 8 ? ":208:" : ":131:") + "fluid:hydrogen@0";
        return electrolyzer(id, batches, batches == 8 ? "methanol" : "methane", batches == 8 ? 4 : 3,
                "hydrogen", 4000, extras);
    }

    private ActiveMachineRun electrolyzer(String id, int batches, String input, int empties,
                                          String output, int mb, List<RecipeStep.ItemAmount> extras) {
        String map = "gt.recipe.electrolyzer";
        var electrolyzer = WorldStation.gtMachine(pos, map, "Electrolyzer II", 2, 0, -1);
        when(rules.canOperateDirectly(electrolyzer)).thenReturn(true);
        var empty = ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell");
        var feed = ItemKey.of("demo:" + input);
        var recipe = new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, map, 2, -1, 20,
                List.of(IngredientSpec.consumed(feed, 1), IngredientSpec.consumed(empty, empties)),
                List.of(), false, ItemKey.fluid(output), mb, extras);
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, electrolyzer, batches, batches * mb,
                Map.of(feed, batches, empty, batches * empties), List.of()), electrolyzer, 0L);
        run.remainingItemsToLoad.clear();
        run.loadedOnce = run.outputBoxesChecked = true;
        return run;
    }

    private void collectStack(MachineProcessAction action, ItemStack stack) {
        collectStack(action, stack, null);
    }

    private void collectStack(MachineProcessAction action, ItemStack stack, ItemStack byproduct) {
        // 同批副产物在主产物核销前已占着下一个输出格。
        if (byproduct != null) {
            gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                    .thenReturn(new GtMachineInspector.SlotLayout(0, 0, 0, 2, -1, -1));
            machine.setInventorySlotContents(0, stack);
            machine.setInventorySlotContents(1, byproduct);
        } else {
            machine.setInventorySlotContents(1, stack);
        }
        for (int tick = 0; tick < 12 && (machine.getStackInSlot(1) != null || action.hasPendingTransfer()); tick++)
            assertEquals(RUNNING, action.tick(mc));
        assertNull(machine.getStackInSlot(0));
        assertNull(machine.getStackInSlot(1));
        assertFalse(action.hasPendingTransfer());
        assertNull(bag.getItemStack());
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"8,32", "2,8", "8,7", "2,3"})
    void electrolyzerCountsOnlyConfirmedHydrogenCellsAcrossVisits(int batches, int first) throws Exception {
        Item hydrogen = filledCell("hydrogen", 1000);
        var carbon = new ItemStack(new Item(), batches);
        var oxygen = new ItemStack(filledCell("oxygen", 1000), batches, 30002);
        var extras = new java.util.ArrayList<RecipeStep.ItemAmount>();
        extras.add(new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(carbon), 1));
        if (batches == 8) extras.add(new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(oxygen), 1));
        var run = electrolysis(true, batches, extras);
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        bag.setInventorySlotContents(0, new ItemStack(hydrogen, 5, 30001));
        collectStack(action, carbon);
        assertEquals(0, run.collectedOutput);
        if (first < batches * 4) {
            collectStack(action, new ItemStack(hydrogen, first, 30001));
            assertEquals(first * 1000, run.collectedOutput);
            assertEquals(first + 5, bag.mainInventory[0].stackSize);
            assertFalse(run.isComplete());
            bag.mainInventory[0].stackSize -= first; // 后续工序先用掉已收部分
            action = visit(run, Mode.COLLECT_OR_TOPUP);
        }
        int last = first < batches * 4 ? batches * 4 - first : first;
        var cells = new ItemStack(hydrogen, last, 30001);
        if (batches == 8) {
            collectStack(action, cells, oxygen);
            assertEquals(8, MachineTransfer.carried(bag, new ItemStack(oxygen.getItem(), 1, 30002)));
        } else collectStack(action, cells);
        assertEquals(last + 5, bag.mainInventory[0].stackSize);
        assertTrue(run.isComplete());
        assertEquals(batches * 4000, run.collectedOutput);
        assertEquals(0, action.drainedFluidMb("hydrogen"));
        assertNull(run.outputDrainReceipt);
        bag.mainInventory[0].stackSize = 5;
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(batches * 4000, run.collectedOutput);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void electrolyzerReconcilesOnePickupOnceAcrossWindowLoss(boolean accepted) throws Exception {
        var run = electrolysis(true, 2, List.of());
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        var cell = filledCell("hydrogen", 500);
        bag.setInventorySlotContents(0, new ItemStack(cell, 6));
        machine.setInventorySlotContents(1, new ItemStack(cell, 8));
        var receipts = ClickReceipts.live();
        captureShift();
        try {
            assertEquals(RUNNING, action.tick(mc));
            assertEquals(14, bag.mainInventory[0].stackSize);
            assertEquals(0, run.collectedOutput);
            if (accepted) receipts.confirmed(link, 5, (short) 1, true);
            assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(link, null, 0));
            if (accepted) {
                assertTrue(receipts.allAcceptedOnSameConnection(link));
                assertTrue(action.tryAcceptBeforeWindowLoss(mc));
                assertEquals(4000, run.collectedOutput);
                assertFalse(action.tryAcceptBeforeWindowLoss(mc));
            }
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
        player.openContainer = null;
        action.cancel(mc);
        player.openContainer = window;
        window.windowId = 25;
        if (!accepted) {
            assertNotNull(run.interruptedTransfer);
            try (var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                    when(walk.tick(mc)).thenReturn(DONE))) {
                action = new MachineProcessAction(run, Mode.COLLECT_OR_TOPUP, true, Map.of());
                assertEquals(RUNNING, action.tick(mc));
            }
            assertEquals(RUNNING, action.tick(mc));
            assertEquals(0, run.collectedOutput);
            bag.mainInventory[0].stackSize = 6;
            ChestWindowSync.applied(window, 25, window.inventorySlots.size());
            for (int i = 0; i < 15; i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(0, run.collectedOutput);
            bag.mainInventory[0].stackSize += 3; // 实收小于原点击预测
            assertEquals(RUNNING, action.tick(mc));
        }
        assertNull(run.interruptedTransfer);
        assertEquals(accepted ? 4000 : 1500, run.collectedOutput);
        verify(mc.playerController, times(1)).windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void electrolyzerOldCellsAreNotNewOutput() {
        var run = electrolysis(true, 2, List.of());
        run.loadedOnce = false;
        var cleanup = new IdleOutputCleanup();
        var slots = ContainerSlotAdapter.inspect(window, run.assignedStation, host);
        var clicks = new GuiClickDriver();
        machine.setInventorySlotContents(1, new ItemStack(filledCell("hydrogen", 1000), 8));
        var status = RUNNING;
        for (int i = 0; i < 10 && status == RUNNING; i++) status = cleanup.tick(mc, window, slots, clicks, pos, run);
        assertEquals(DONE, status, cleanup.failure);
        assertEquals(8, bag.mainInventory[0].stackSize);
        assertEquals(0, run.collectedOutput);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void electrolyzerSameFluidInTankAndCellsCountsOnlyThePrimaryRoute(boolean cells) throws Exception {
        var run = electrolysis(cells, 2, List.of(new RecipeStep.ItemAmount(
                cells ? ItemKey.fluid("hydrogen") : ItemKey.of("demo:hydrogen_cell"), 1)));
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        var product = new ItemStack(filledCell("hydrogen", 1000), 2);
        collectStack(action, product.copy());
        assertEquals(cells ? 2000 : 0, run.collectedOutput);
        var tank = mock(FluidSlotSyncHandler.class);
        var liquid = ItemKeyAdapter.getContainedFluid(product);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var empty = new ItemStack(new DirectFluidInputTest.Cell());
            bag.setInventorySlotContents(5, empty);
            when(tank.canDrainSlot()).thenReturn(true);
            when(tank.getValue()).thenReturn(liquid);
            var drain = new MachineTransfer.Fluid(mc, window, tank, empty, liquid, null, product,
                    1000, 1, false, true, false);
            for (var entry : Map.of("fluid", drain, "fluidTank", tank).entrySet()) {
                var field = MachineProcessAction.class.getDeclaredField(entry.getKey());
                field.setAccessible(true);
                field.set(action, entry.getValue());
            }
            drain.sent = 1;
            when(tank.getValue()).thenReturn(null);
            bag.setInventorySlotContents(5, new ItemStack(product.getItem()));
            assertEquals(RUNNING, action.tick(mc));
            assertEquals(!cells, run.outputDrainReceipt != null);
            assertEquals(RUNNING, action.tick(mc));
            assertNull(run.outputDrainReceipt);
        }
        assertEquals(1000, action.drainedFluidMb("hydrogen"));
        assertEquals(cells ? 2000 : 1000, run.collectedOutput);
    }

    @Test void onlyThisWindowsPowerPacketConfirmsTheSwitch() {
        var sync = new com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync(pos, "powerSwitch");
        var gui = mock(com.cleanroommc.modularui.screen.ModularContainer.class, RETURNS_DEEP_STUBS);
        var data = mock(com.cleanroommc.modularui.factory.PosGuiData.class);
        when(gui.getGuiData()).thenReturn(data);
        when(data.getX()).thenReturn(pos.x);
        when(data.getY()).thenReturn(pos.y);
        when(data.getZ()).thenReturn(pos.z);
        var panel = gui.getSyncManager().getMainPSM();
        var toggle = mock(BooleanSyncValue.class);
        var previous = mock(Runnable.class);
        when(toggle.getChangeListener()).thenReturn(previous);
        doReturn(toggle).when(panel).findSyncHandlerNullable("powerSwitch");
        sync.attempt.beginUse();
        sync.attempt.endUse();
        sync.attempt.observe("machine", gui, true);
        var callback = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(toggle).setChangeListener(callback.capture());
        when(toggle.getBoolValue()).thenReturn(true);
        assertFalse(sync.powerSynced(gui));
        callback.getValue().run();
        verify(previous).run();
        verify(toggle).setChangeListener(previous);
        assertTrue(sync.powerSynced(gui));
        assertFalse(sync.powerSynced(window));
        verify(panel, never()).findSyncHandlerNullable("mufflerSyncer");
    }

    @ParameterizedTest @ValueSource(strings = {"finish", "cancel", "lostWindow", "reconnect", "long",
            "discard", "retry", "disabled", "intent", "nearbyRetry", "staysOff", "noPacket", "permanent", "stutter", "missingSwitch"})
    void takeOverOldBatchBeforeLoadingAndConfirmRestart(String scenario, @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var dataDir = Minecraft.class.getDeclaredField("mcDataDir");
        dataDir.setAccessible(true);
        dataDir.set(mc, dir.toFile());
        var info = mock(net.minecraft.world.storage.WorldInfo.class);
        when(mc.theWorld.getWorldInfo()).thenReturn(info);
        when(info.getWorldName()).thenReturn("lathe-test");
        var id = java.util.UUID.randomUUID();
        when(player.getUniqueID()).thenReturn(id);
        allowed = true;
        var running = new java.util.concurrent.atomic.AtomicBoolean(true);
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenAnswer(c -> running.get());
        var server = new java.util.concurrent.atomic.AtomicBoolean(!scenario.equals("disabled"));
        var observed = new java.util.concurrent.atomic.AtomicBoolean(server.get());
        var delayed = new java.util.concurrent.atomic.AtomicInteger();
        var changes = new java.util.ArrayList<Boolean>();
        var power = mock(BooleanSyncValue.class);
        when(power.getBoolValue()).thenAnswer(c -> observed.get());
        doAnswer(c -> {
            boolean on = c.getArgument(0);
            changes.add(on);
            if ((scenario.equals("retry") || scenario.equals("nearbyRetry")) && on && changes.size() == 2) delayed.set(14);
            else if (!on || !scenario.equals("permanent") && (!scenario.equals("staysOff") || changes.size() > 3))
                server.set(on);
            observed.set(on); // 按钮的本地预测不能代替第二个窗口的读数
            return null;
        }).when(power).setBoolValue(anyBoolean());
        var rod = new ItemStack(new Item(), 3);
        try (var windows = mockStatic(HeadlessContainerHelper.class);
             var controls = mockStatic(MachineProcessAction.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, ctx) -> {
                 when(walk.tick(mc)).thenAnswer(c -> {
                     player.openContainer = window;
                     return DONE;
                 });
                 when(walk.powerSynced(window)).thenAnswer(c -> {
                     if (scenario.equals("missingSwitch")) return false;
                     if (scenario.equals("noPacket") && changes.size() >= 2 && delayed.getAndIncrement() < 80) return false;
                     if (scenario.equals("retry") && delayed.getAndDecrement() > 0) {
                         assertTrue(observed.get());
                         assertEquals(MachinePower.State.STARTING, MachinePower.pending(mc, station, host));
                         return false;
                     }
                     observed.set(server.get());
                     return true;
                 });
             })) {
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenAnswer(c -> player.openContainer);
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(c -> player.openContainer = null);
            controls.when(() -> MachineProcessAction.powerSwitch(window)).thenReturn(power);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(rod.getItem())).thenReturn("demo:rod");
            var run = run(1);
            var load = visit(run, Mode.LOAD_ONLY);
            load.withInputLoans(new MachineInputLoans(), () -> false, Map::of);
            if (scenario.equals("stutter")) {
                var read = IGregTechTileEntity.class.getMethod("getProgress");
                when((Integer) read.invoke(host)).thenReturn(-100);
                assertEquals(DONE, finish(load), load::getFailureReason);
                assertTrue(load.yieldingOldBatch());
                assertTrue(changes.isEmpty());
                assertFalse(run.loadedOnce);
                assertNull(machine.getStackInSlot(0));
                assertNull(MachinePower.pending(mc, station, host));
                return;
            }
            if (scenario.equals("disabled") || scenario.equals("missingSwitch")) {
                assertEquals(FAILED, finish(load));
                if (scenario.equals("missingSwitch")) {
                    assertFalse(load.occupiedBeforeLoad());
                    assertEquals(IExecutionStep.PreLoadFailure.UNREAD, load.preLoadFailure());
                    assertTrue(run.hasUntouchedInputs());
                }
                assertTrue(changes.isEmpty());
                assertNull(machine.getStackInSlot(0));
                return;
            }
            assertEquals(RUNNING, load.tick(mc));
            assertEquals(List.of(false), changes);
            assertNull(player.openContainer);
            assertEquals(MachinePower.State.STOPPING, MachinePower.pending(mc, station, host));
            if (scenario.equals("discard") || scenario.equals("intent") || scenario.equals("nearbyRetry")) {
                load.cancel(mc);
                if (scenario.equals("intent")) MachinePower.unload();
                when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
                try (var registry = mockStatic(StationRegistry.class);
                     var chat = mockStatic(TaskManager.class);
                     var factory = mockStatic(WalkAndOpenAction.class)) {
                    var stations = mock(StationRegistry.class);
                    registry.when(StationRegistry::get).thenReturn(stations);
                    if (scenario.equals("nearbyRetry")) {
                        gt.when(() -> GtMachineInspector.inspectTileEntity(mc.theWorld, host, pos)).thenReturn(station);
                        when(rules.isPublicStationPermitted(same(station), any())).thenReturn(true);
                    } else when(stations.getStationAt(pos)).thenReturn(station);
                    var open = mock(WalkAndOpenAction.class);
                    factory.when(() -> WalkAndOpenAction.powerMachine(pos, station.displayName, null, true)).thenReturn(open);
                    when(open.powerSynced(window)).thenReturn(true);
                    when(open.tick(mc)).thenAnswer(c -> {
                        player.openContainer = window;
                        observed.set(server.get());
                        return DONE;
                    });
                    for (int tick = 0; tick < 50; tick++) MachinePower.recoverNearby(mc, true);
                    if (scenario.equals("intent")) {
                        assertEquals(List.of(false), changes);
                        assertEquals(MachinePower.State.UNVERIFIED, MachinePower.pending(mc, station, host));
                        verifyNoInteractions(open);
                        return;
                    }
                    if (scenario.equals("nearbyRetry")) {
                        assertEquals(MachinePower.State.STOPPED, MachinePower.pending(mc, station, host));
                        for (int tick = 0; tick < 640; tick++) MachinePower.recoverNearby(mc, true);
                        assertEquals(List.of(false, true, true), changes);
                    } else assertEquals(List.of(false, true), changes);
                    assertNull(MachinePower.pending(mc, station, host));
                    assertNull(machine.getStackInSlot(0));
                    assertFalse(run.loadedOnce);
                    verifyNoInteractions(mc.playerController);
                }
                return;
            }
            if (scenario.equals("cancel") || scenario.equals("reconnect")) {
                if (scenario.equals("reconnect")) {
                    for (int tick = 0; tick < 3; tick++) assertEquals(RUNNING, load.tick(mc));
                    assertEquals(MachinePower.State.STOPPED, MachinePower.pending(mc, station, host));
                    MachinePower.unload();
                    var file = dir.resolve("config/gtnhrts/recovery").resolve(id.toString()).resolve("local_lathe-test_d0.power");
                    var data = new java.util.Properties();
                    try (var in = java.nio.file.Files.newInputStream(file)) { data.load(in); }
                    data.replaceAll((k, v) -> v.toString().replaceFirst(",[0-9]+,", ",1,"));
                    try (var out = java.nio.file.Files.newOutputStream(file)) { data.store(out, null); }
                    var rebuilt = mock(TileEntity.class, withSettings().extraInterfaces(IGregTechTileEntity.class));
                    when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(rebuilt);
                    assertEquals(MachinePower.State.STOPPED, MachinePower.pending(mc, station, rebuilt));
                    when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(host);
                } else load.cancel(mc);
                run = run(1);
                load = new MachineProcessAction(run, Mode.LOAD_ONLY, true, Map.of());
                load.withInputLoans(new MachineInputLoans(), () -> false, Map::of);
            }
            for (int tick = 0; tick < 10; tick++) assertEquals(RUNNING, load.tick(mc));
            assertEquals(MachinePower.State.STOPPED, MachinePower.pending(mc, station, host));
            assertEquals(44, ingots.stackSize);
            assertNull(machine.getStackInSlot(0));
            if (scenario.equals("long")) {
                var progress = new java.util.concurrent.atomic.AtomicInteger(1);
                var read = IGregTechTileEntity.class.getMethod("getProgress");
                when((Integer) read.invoke(host)).thenAnswer(c -> progress.incrementAndGet());
                assertEquals(DONE, finish(load));
                assertTrue(load.yieldingOldBatch());
                assertFalse(run.loadedOnce);
                assertNull(machine.getStackInSlot(0));
                assertFalse(server.get());
                load = new MachineProcessAction(run, Mode.LOAD_ONLY, true, Map.of());
                load.withInputLoans(new MachineInputLoans(), () -> false, Map::of);
            }
            if (scenario.equals("lostWindow")) {
                player.openContainer = null;
                assertEquals(RUNNING, load.tick(mc));
            }
            running.set(false);
            machine.setInventorySlotContents(1, rod.copy());
            assertEquals(DONE, finish(load), load::getFailureReason);
            if (scenario.equals("permanent")) {
                for (int visit = 2; visit <= 3; visit++) {
                    assertTrue(load.yieldingRestart());
                    load = new MachineProcessAction(run, Mode.LOAD_ONLY, true, Map.of());
                    load.withInputLoans(new MachineInputLoans(), () -> false, Map::of);
                    assertEquals(visit == 2 ? DONE : FAILED, finish(load), load::getFailureReason);
                    assertEquals(visit, run.restartVisits);
                    assertEquals(44, machine.getStackInSlot(0).stackSize);
                    assertEquals(0, run.remainingItemsToLoad.get(key));
                    assertEquals(0, run.collectedOutput);
                    assertFalse(run.isComplete());
                }
                assertEquals(MachinePower.State.STARTING, MachinePower.pending(mc, station, host));
                assertFalse(load.yieldingRestart());
                return;
            }
            if (scenario.equals("staysOff") || scenario.equals("noPacket")) {
                assertTrue(load.yieldingRestart());
                assertEquals(MachinePower.State.STARTING, MachinePower.pending(mc, station, host));
                assertEquals(0, run.remainingItemsToLoad.get(key));
                assertEquals(44, machine.getStackInSlot(0).stackSize);
                assertFalse(run.isComplete());
                delayed.set(0);
                if (scenario.equals("noPacket")) delayed.set(80);
                var revisit = new MachineProcessAction(run, Mode.LOAD_ONLY, true, Map.of());
                revisit.withInputLoans(new MachineInputLoans(), () -> false, Map::of);
                assertEquals(DONE, finish(revisit), revisit::getFailureReason);
                assertFalse(revisit.yieldingRestart());
                assertEquals(0, run.restartVisits);
            }
            assertEquals(3, MachineTransfer.carried(bag, rod));
            assertEquals(0, run.collectedOutput);
            assertEquals(44, machine.getStackInSlot(0).stackSize);
            assertEquals(0, run.remainingItemsToLoad.get(key));
            assertEquals(scenario.equals("staysOff") ? List.of(false, true, true, true)
                    : scenario.equals("retry") ? List.of(false, true, true) : List.of(false, true), changes);
            assertNull(MachinePower.pending(mc, station, host));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"restore", "full", "slots"})
    void displacedStacksShareOneBagAndOnlyTheUnreturnedBalanceSurvives(
            String settlement, @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var field = Minecraft.class.getDeclaredField("mcDataDir");
        field.setAccessible(true);
        field.set(mc, dir.toFile());
        var info = mock(net.minecraft.world.storage.WorldInfo.class);
        when(mc.theWorld.getWorldInfo()).thenReturn(info);
        when(info.getWorldName()).thenReturn("custody");
        when(player.getUniqueID()).thenReturn(java.util.UUID.randomUUID());
        allowed = true;
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 2, 2, 0, -1, -1));
        var item = new Item();
        var sample = new ItemStack(item, 32);
        sample.setTagCompound(new NBTTagCompound());
        sample.getTagCompound().setString("grade", "10K");
        try (var ids = mockStatic(Item.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var chat = mockStatic(TaskManager.class)) {
            ids.when(() -> Item.getIdFromItem(item)).thenReturn(1234);
            ids.when(() -> Item.getItemById(1234)).thenReturn(item);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("demo:old");
            var old = ItemKeyAdapter.fromStack(sample);
            var first = new MachineInputLoans();
            var run = run(1);
            for (int slot = 0; slot < 2; slot++) {
                machine.setInventorySlotContents(slot, sample.copy());
                var move = new MachineTransfer.Solid(bag, MachineTransfer.Kind.STORE_INPUT, window.getSlot(slot),
                        sample, old, 32, 0);
                machine.setInventorySlotContents(slot, null);
                bag.setInventorySlotContents(11 + slot, sample.copy());
                first.take(run, host, move, 32);
                MachineCustody.remember(mc, first, first.latest());
            }
            var next = new MachineInputLoans();
            MachineCustody.recover(mc, next, run, host, Map::of);
            assertFalse(next.pending());
            first.releaseForNextOrder();
            MachineCustody.clear();
            player.inventoryContainer = new net.minecraft.inventory.ContainerChest(bag,
                    new net.minecraft.inventory.InventoryBasic("player", false, 9));
            bag.setInventorySlotContents(11, null);
            bag.setInventorySlotContents(12, null);
            com.gtnhrts.interaction.window.InventoryReturnSync.slotApplied(player.inventoryContainer, 10);
            MachineInputLoans.observeInventory(mc);
            MachineCustody.clear();
            bag.setInventorySlotContents(11, sample.copy());
            bag.setInventorySlotContents(12, sample.copy());
            com.gtnhrts.interaction.window.InventoryReturnSync.windowApplied(player.inventoryContainer);
            MachineInputLoans.observeInventory(mc);
            bag.setInventorySlotContents(11, null);
            com.gtnhrts.interaction.window.InventoryReturnSync.slotApplied(player.inventoryContainer, 11);
            MachineInputLoans.observeInventory(mc);
            bag.setInventorySlotContents(14, sample.copy());
            com.gtnhrts.interaction.window.InventoryReturnSync.slotApplied(player.inventoryContainer, 14);
            for (int i = 0; i < 8; i++) MachineInputLoans.observeInventory(mc);
            bag.setInventorySlotContents(11, bag.getStackInSlot(14));
            bag.setInventorySlotContents(14, null);
            MachineCustody.clear();
            var extra = sample.copy();
            extra.stackSize = 1;
            bag.setInventorySlotContents(13, extra);
            var fresh = run(1);
            MachineCustody.recover(mc, next, fresh, host, () -> Map.of(old, 65));
            assertFalse(next.pending());
            MachineCustody.recover(mc, next, fresh, host, Map::of);
            assertEquals(64, next.held(sample));
            assertEquals(1, next.latest().number());
            machine.setInventorySlotContents(1, ingots.copy());
            var blocked = visit(fresh, Mode.RESTORE_INPUT, "RETRIEVE_AND_CLEANUP");
            blocked.withInputLoans(next, () -> false, Map::of);
            assertEquals(FAILED, finish(blocked));
            next.finish(false, blocked.getFailureReason());
            assertEquals(0, next.latest().number());
            player.openContainer = window;
            var restore = visit(fresh, Mode.RESTORE_INPUT, "RETRIEVE_AND_CLEANUP");
            restore.withInputLoans(next, () -> false, Map::of);
            assertEquals(DONE, finish(restore));
            next.finish(true, "");
            assertFalse(next.pending());
            assertEquals(32, next.held(sample));
            next.releaseForNextOrder();
            MachineCustody.clear();
            machine.setInventorySlotContents(1, null);
            player.openContainer = window;
            var last = new MachineInputLoans();
            if (!settlement.equals("restore")) {
                com.gtnhrts.interaction.window.InventoryReturnSync.windowApplied(player.inventoryContainer);
                MachineInputLoans.observeInventory(mc);
                bag.setInventorySlotContents(11, null);
                bag.setInventorySlotContents(12, null);
                bag.setInventorySlotContents(13, null);
                if (settlement.equals("slots")) {
                    for (int slot = 11; slot <= 13; slot++)
                        com.gtnhrts.interaction.window.InventoryReturnSync.slotApplied(player.inventoryContainer, slot);
                } else com.gtnhrts.interaction.window.InventoryReturnSync.windowApplied(player.inventoryContainer);
                for (int i = 0; i < 8; i++) MachineInputLoans.observeInventory(mc);
                bag.setInventorySlotContents(11, sample.copy());
                MachineCustody.clear();
                MachineCustody.recover(mc, last, fresh, host, Map::of);
                assertFalse(last.pending());
                return;
            }
            MachineCustody.recover(mc, last, fresh, host, Map::of);
            assertEquals(32, last.held(sample));
            assertEquals(1, last.latest().number());
            restore = visit(fresh, Mode.RESTORE_INPUT, "RETRIEVE_AND_CLEANUP");
            restore.withInputLoans(last, () -> false, Map::of);
            assertEquals(DONE, finish(restore));
            last.finish(true, "");
            assertFalse(last.pending());
            assertEquals(1, MachineTransfer.carried(bag, sample));
            MachineCustody.clear();
            bag.setInventorySlotContents(11, sample.copy());
            MachineCustody.recover(mc, last, fresh, host, Map::of);
            assertFalse(last.pending());
        }
    }

    @Test void onlyAnUnloadedRunCanSampleAnOutputDiscoveredOnArrival() {
        var run = run(1);
        var box = pos.up();
        gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, pos, false)).thenReturn(List.of(box));
        when(rules.isStorageReadable(eq(box), any(BlockPos3.class), eq(run.stage.recipe.primaryOutput))).thenReturn(true);
        var output = new AdjacentOutput();
        assertTrue(output.sampleOnArrival(mc, run, window));
        assertFalse(run.outputBoxesChecked);
        assertEquals(-1, run.outputBoxes.get(box).initialCount());
        assertFalse(output.sampleOnArrival(mc, run, window));
        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(pos, null, 17));
        assertFalse(new AdjacentOutput().sampleOnArrival(mc, run, window));
        assertEquals(17, run.outputBoxes.get(box).initialCount());
        run.outputBoxes.clear();
        run.loadedOnce = true;
        assertFalse(new AdjacentOutput().sampleOnArrival(mc, run, window));
        assertTrue(run.outputBoxes.isEmpty());
    }

    @Test void stoppedCastingCanCollectFromBarrelButOnlyAfterTheLastCycle() throws Exception {
        var run = org.mockito.Mockito.spy(run(1));
        doReturn(true).when(run).watchingMold();
        run.loadedOnce = true;
        var box = pos.offset(0, -1, 0);
        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(pos, null, 0));
        gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, pos, false)).thenReturn(List.of(box));
        var action = visit(run, Mode.FULL, "WAIT_AND_COLLECT");
        var ctor = MachineProcessAction.CastingSwitch.class.getDeclaredConstructor(TileEntity.class, String.class, int.class);
        ctor.setAccessible(true);
        run.castingSwitch = ctor.newInstance(host, "molten.ptfe", 1000);
        var stopped = MachineProcessAction.CastingSwitch.class.getDeclaredField("stopped");
        stopped.setAccessible(true);
        var collect = MachineProcessAction.class.getDeclaredMethod("tryBeginAdjacentAutoOutputHarvest",
                Minecraft.class, boolean.class, ContainerSlotAdapter.class);
        collect.setAccessible(true);
        var toggle = mock(BooleanSyncValue.class);
        try (var switches = mockStatic(MachineProcessAction.class, CALLS_REAL_METHODS)) {
            switches.when(() -> MachineProcessAction.powerSwitch(window)).thenReturn(toggle);
            assertEquals(false, collect.invoke(action, mc, false, null), "external stop");
            stopped.setBoolean(run.castingSwitch, true);
            assertEquals(false, collect.invoke(action, mc, true, null), "last batch still active");
            assertEquals(true, collect.invoke(action, mc, false, null));
            assertEquals(0, run.collectedOutput);
            assertNotNull(run.castingSwitch, "must return to restore the switch");
            verify(toggle, never()).setBoolValue(anyBoolean());
        }
    }

    private ActiveMachineRun run(int perBatch) {
        return run(IngredientSpec.consumed(key, perBatch), Map.of(key, 44), 44 / perBatch);
    }

    private ActiveMachineRun run(IngredientSpec input, Map<ItemKey, Integer> needs, int batches) {
        var recipe = new RecipeStep("lathe", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", 1, -1, 20,
                List.of(input), List.of(), false, ItemKey.of("demo:rod"), 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, batches, batches, needs, List.of());
        var run = new ActiveMachineRun(stage, station, 0L);
        run.outputBoxesChecked = true;
        return run;
    }

    @ParameterizedTest @ValueSource(ints = {10, 2})
    void delayedCircuitMustAppearAndConfirmBeforeLoading(int number) throws Exception {
        allowed = true;
        var recipe = new RecipeStep("configured", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, number, 20,
                List.of(IngredientSpec.consumed(key, 1)), List.of(), false, ItemKey.of("demo:plate"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1,
                Map.of(key, 1), List.of()), station, 0L);
        run.outputBoxesChecked = true;
        var action = visit(run, Mode.LOAD_ONLY, "CONFIGURE_CIRCUIT");
        try (var circuit = mockStatic(com.gtnhrts.interaction.click.GtCircuitHelper.class)) {
            circuit.when(() -> com.gtnhrts.interaction.click.GtCircuitHelper.normalizeRequiredCircuit(anyInt()))
                    .thenCallRealMethod();
            for (int i = 0; i < 12; i++) assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            circuit.when(() -> com.gtnhrts.interaction.click.GtCircuitHelper.hasGhostCircuit(eq(window), any()))
                    .thenReturn(true);
            for (int i = 0; i < 6; i++) assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            assertNull(machine.getStackInSlot(0));
            assertEquals(1, run.remainingItemsToLoad.get(key));
            circuit.verify(() -> com.gtnhrts.interaction.click.GtCircuitHelper.trySetCircuit(eq(window), any(), eq(number)), times(1));
            circuit.when(() -> com.gtnhrts.interaction.click.GtCircuitHelper.readCurrentCircuit(eq(window), eq(host), any()))
                    .thenReturn(number);
            assertEquals(DONE, finish(action), action::getFailureReason);
            assertEquals(0, run.remainingItemsToLoad.get(key));
            assertEquals(1, machine.getStackInSlot(0).stackSize);
        }
    }

    // Enter the same phase that follows walking, opening and circuit configuration.
    private MachineProcessAction visit(ActiveMachineRun run, Mode mode) throws Exception {
        return visit(run, mode, mode == Mode.RESTORE_TOOL ? "RETRIEVE_AND_CLEANUP"
                : mode == Mode.COLLECT_OR_TOPUP ? "WAIT_AND_COLLECT" : "INSERT_INPUTS");
    }

    private MachineProcessAction visit(ActiveMachineRun run, Mode mode, String phase) throws Exception {
        var action = new MachineProcessAction(run, mode, true, Map.of());
        for (var pair : Map.<String, Object>of("phase", phase, "machineWindow", window, "machineWindowId", 5,
                "machineTile", host, "machineConnection", link, "openedMachine", true).entrySet()) {
            var field = MachineProcessAction.class.getDeclaredField(pair.getKey());
            field.setAccessible(true);
            field.set(action, field.getType().isEnum() ? Arrays.stream(field.getType().getEnumConstants())
                    .filter(v -> v.toString().equals(phase)).findFirst().orElseThrow() : pair.getValue());
        }
        return action;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false", "false,false", "true,true"})
    void inputRefillVerifiesPowerBeforePourAndAfterCursorReturn(boolean enabled, boolean abort) throws Exception {
        var run = run(1);
        run.collectedOutput = run.stage.expectedOutputCount;
        run.remainingItemsToLoad.clear();
        run.borrowedFluid = "water";
        run.borrowedMb = 500_000;
        run.recordPouredInputFluid("water", 500_000);
        var action = visit(run, Mode.FULL, "RETRIEVE_AND_CLEANUP");
        var item = new DirectFluidInputTest.PortableTank();
        var carrier = new ItemStack(item);
        item.fill(carrier, fluid(20_000), true);
        bag.setInventorySlotContents(9, carrier);
        var backing = new FluidTank(4_000_000);
        backing.setFluid(fluid(500_000));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        var events = new java.util.ArrayList<String>();
        var power = mock(BooleanSyncValue.class);
        var server = new java.util.concurrent.atomic.AtomicBoolean(enabled);
        var observed = new java.util.concurrent.atomic.AtomicBoolean(enabled);
        when(power.getBoolValue()).thenAnswer(call -> observed.get());
        doAnswer(call -> {
            assertNull(bag.getItemStack());
            server.set(call.getArgument(0));
            events.add(server.get() ? "start" : "stop");
            return null;
        }).when(power).setBoolValue(anyBoolean());
        var readback = mock(WalkAndOpenAction.class);
        when(readback.tick(mc)).thenAnswer(call -> {
            observed.set(server.get());
            events.add("read " + observed.get());
            if (abort && !server.get()) {
                backing.setFluid(fluid(499_999));
                tank.setValue(backing.getFluid(), false, false);
            }
            return DONE;
        });
        try (var access = mockStatic(HeadlessContainerHelper.class);
             var walk = mockStatic(WalkAndOpenAction.class);
             var machine = mockStatic(MachineProcessAction.class, CALLS_REAL_METHODS);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            access.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(window);
            walk.when(() -> WalkAndOpenAction.blueprintMachine(pos, station.displayName, "powerSwitch")).thenReturn(readback);
            machine.when(() -> MachineProcessAction.powerSwitch(window)).thenReturn(power);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenAnswer(call -> {
                assertFalse(server.get());
                assertFalse(observed.get());
                assertEquals(500_000, run.borrowedMb);
                var held = bag.getItemStack();
                if (item.getFluid(held) != null) {
                    events.add("pour");
                    var added = item.drain(held, 20_000, true);
                    backing.setFluid(fluid(backing.getFluidAmount() + added.amount));
                } else {
                    events.add("drain");
                    assertEquals(520_000, item.fill(held, backing.getFluid(), true));
                    backing.setFluid(null);
                }
                tank.setValue(backing.getFluid(), false, false);
                return true;
            });
            if (abort) {
                for (int i = 0; i < 30 && events.size() < 5; i++) assertEquals(RUNNING, action.tick(mc));
                assertEquals(List.of("read true", "stop", "read false", "start", "read true"), events);
                assertFalse(action.hasPendingTransfer());
                assertEquals(500_000, run.borrowedMb);
                assertNull(bag.getItemStack());
                return;
            }
            for (int i = 0; i < 50 && run.borrowedMb != 0; i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(enabled ? List.of("read true", "stop", "read false", "pour", "drain", "start", "read true")
                    : List.of("read false", "pour", "drain"), events);
            assertEquals(0, run.borrowedMb);
            assertEquals(500_000, run.getPouredInputFluidMb("water"));
            assertEquals(run.stage.expectedOutputCount, run.collectedOutput);
            assertEquals(0, backing.getFluidAmount());
            assertEquals(520_000, item.getFluid(bag.getStackInSlot(9)).amount);
            assertNull(bag.getItemStack());
            assertFalse(action.hasPendingTransfer());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"molten.iron", "liquid_nitrogen"})
    void unsafeInputLiquidCannotStartAWithdrawal(String name) throws Exception {
        var run = run(1);
        var loans = new MachineInputLoans();
        var backing = new FluidTank(50_000);
        var liquid = fluid(50_000);
        when(liquid.getFluid()).thenReturn(new net.minecraftforge.fluids.Fluid(name));
        // The shared water fixture's copy() normally constructs another water sample.
        when(liquid.copy()).thenReturn(liquid);
        assertTrue(com.gtnhrts.production.execution.HotItemSafetyHelper.isHotKey(ItemKey.fluid(name)));
        backing.setFluid(liquid);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(liquid, false, false);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var action = visit(run, Mode.LOAD_ONLY);
            action.withInputLoans(loans, () -> false, Map::of);
            var warning = assertThrows(ClickReceipts.Hold.class, () -> finish(action));
            assertTrue(warning.getMessage().contains(name), warning.getMessage());
            assertFalse(run.drainSupply.pending());
            assertFalse(loans.pending());
            verifyNoInteractions(mc.playerController);
        }
    }

    private IExecutionStep.Status finish(MachineProcessAction action) {
        for (int t = 0; t < 90; t++) {
            var result = action.tick(mc);
            if (result != RUNNING) return result;
        }
        return fail("visit did not finish: " + action.diagnosticDetail());
    }

    @ParameterizedTest @ValueSource(strings = {"returned", "installed", "unsynced", "noWafers"})
    void idleLaserRestoresOnlyTheMissingLensWithoutReloadingFourWafers(String state) throws Exception {
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 2, 2, 0, -1, -1));
        var lens = new Item() {{ setHasSubtypes(true); }};
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(lens)).thenReturn("gregtech:gt.metaitem.01");
            var sample = new ItemStack(lens, 1, 24500);
            var required = ItemKeyAdapter.fromStack(sample);
            var recipe = new RecipeStep("engrave", RecipeStep.Kind.GT_MACHINE, "gt.recipe.laserengraver", 1, -1, 20,
                    List.of(IngredientSpec.consumed(key, 1), IngredientSpec.nonConsumedCatalyst(required)),
                    List.of(), false, ItemKey.of("demo:wafer"), 1, List.of());
            var stage = new ProductionPlan.PlannedStage(0, recipe, station, 4, 4, Map.of(key, 4), List.of(required));
            var run = new ActiveMachineRun(stage, station, 0);
            run.outputBoxesChecked = run.loadedOnce = true;
            run.remainingItemsToLoad.put(key, 0);
            run.catalystsToLoad.clear();
            run.catalystsLoaded.add(required);
            allowed = true;
            if (!state.equals("noWafers")) machine.setInventorySlotContents(0, new ItemStack(ingots.getItem(), 4));
            if (state.equals("installed")) machine.setInventorySlotContents(1, sample.copy());
            bag.setInventorySlotContents(35, sample.copy());
            if (!state.equals("unsynced")) ChestWindowSync.applied(window, 5, window.inventorySlots.size());
            var action = visit(run, Mode.COLLECT_OR_TOPUP);
            assertEquals(DONE, finish(action), action.getFailureReason());
            assertEquals(state.equals("returned") ? 0 : 1, MachineTransfer.carried(bag, sample));
            assertEquals(state.equals("returned") || state.equals("installed") ? 1 : 0,
                    MachineTransfer.count(machine.getStackInSlot(1), sample));
            assertEquals(44, ingots.stackSize);
            assertEquals(List.of(required), run.catalystsLoaded);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void laserUsesTheOrdersLensThenReturnsTheRubyToItsOriginalSlotUnlessOccupied(boolean occupied) throws Exception {
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 2, 2, 0, -1, -1));
        var lens = new Item() {{ setHasSubtypes(true); }};
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(lens)).thenReturn("gregtech:gt.metaitem.01");
            var ruby = new ItemStack(lens, 1, 24502);
            var garnet = new ItemStack(lens, 1, 24528);
            ItemKey required = ItemKeyAdapter.fromStack(garnet);
            var recipe = new RecipeStep("engrave", RecipeStep.Kind.GT_MACHINE, "gt.recipe.laserengraver", 1, -1, 20,
                    List.of(IngredientSpec.consumed(key, 1), IngredientSpec.nonConsumedCatalyst(required)),
                    List.of(), false, ItemKey.of("demo:wafer"), 1, List.of());
            var stage = new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(key, 1), List.of(required));
            var run = new ActiveMachineRun(stage, station, 0);
            run.outputBoxesChecked = true;
            var tools = new MachineToolLoans();
            allowed = true;
            ingots.stackSize = 1;
            machine.setInventorySlotContents(1, ruby.copy());
            bag.setInventorySlotContents(11, garnet.copy());
            var load = visit(run, Mode.LOAD_ONLY).withToolLoans(tools);
            assertEquals(DONE, finish(load), load.getFailureReason());
            assertTrue(tools.pending());
            assertEquals(1, MachineTransfer.carried(bag, ruby));
            assertEquals(0, MachineTransfer.carried(bag, garnet));
            assertEquals(1, MachineTransfer.count(machine.getStackInSlot(0), garnet)
                    + MachineTransfer.count(machine.getStackInSlot(1), garnet));
            assertEquals(List.of(required), run.catalystsLoaded);

            // The job is complete and its own non-consumed lens has been collected.
            machine.setInventorySlotContents(0, null);
            machine.setInventorySlotContents(1, occupied ? new ItemStack(ingots.getItem(), 1) : null);
            bag.setInventorySlotContents(11, garnet.copy());
            run.catalystsLoaded.clear();
            run.collectedOutput = 1;
            player.openContainer = window;
            var restore = visit(run, Mode.RESTORE_TOOL).withToolLoans(tools);
            assertEquals(occupied ? FAILED : DONE, finish(restore), restore.getFailureReason());
            assertEquals(occupied ? 1 : 0, MachineTransfer.carried(bag, ruby));
            assertEquals(1, MachineTransfer.carried(bag, garnet));
            assertEquals(1, MachineTransfer.count(machine.getStackInSlot(1), occupied ? ingots : ruby));
            assertNull(machine.getStackInSlot(0));
            assertNull(bag.getItemStack());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"same", "reserved", "full", "noBulk", "carried", "default"})
    void measuredStorageTanksRespectOrderAndMustBeAvailableAndRefillable(String scenario) throws Exception {
        var item = new DirectFluidInputTest.PortableTank();
        var empty = ItemKey.of("demo:tank", 0);
        var same = ItemKey.of("demo:tank#fluid=water", 0)
                .withBulkContents(4_000_000, scenario.equals("full") ? 4_000_000 : 15_000, 1);
        var cell = new DirectFluidInputTest.PortableTank() {
            @Override public int getCapacity(ItemStack stack) { return 1000; }
        };
        var bagTank = new ItemStack(item);
        item.fill(bagTank, fluid(5000), true);
        bag.setInventorySlotContents(9, scenario.equals("carried") ? bagTank : new ItemStack(cell));
        var a = new BlockPos3(10, 2, 1);
        var b = new BlockPos3(11, 2, 1);
        var backing = new FluidTank(50_000);
        backing.setFluid(fluid(50_000));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        var request = new com.gtnhrts.production.execution.DrainResupply();
        var saved = RtsConfig.fluidCarrierOrder;
        var preference = RtsConfig.preferredFluidContainer;
        RtsConfig.preferredFluidContainer = "AUTO";
        RtsConfig.fluidCarrierOrder = scenario.equals("default") ? new ItemModelOrder()
                : new ItemModelOrder("demo:tank@0", "IC2:itemFluidCell@0");
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var registry = mockStatic(com.gtnhrts.world.StationRegistry.class);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            var stores = mock(com.gtnhrts.world.StationRegistry.class);
            registry.when(com.gtnhrts.world.StationRegistry::get).thenReturn(stores);
            when(stores.getFetchSnapshot(anyMap())).thenReturn(scenario.equals("noBulk") ? Map.of()
                    : Map.of(a, Map.of(empty, 1), b, Map.of(same, 1)));
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(
                    same(player), any(ItemStack.class))).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("demo:tank");
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("IC2:itemFluidCell");
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            adapter.when(() -> ItemKeyAdapter.toStack(empty)).thenAnswer(call -> new ItemStack(item));
            adapter.when(() -> ItemKeyAdapter.toFluidStack(ItemKey.fluid("water"), 15_000))
                    .thenAnswer(call -> fluid(15_000));
            var slots = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(window, station, host);
            var choice = request.selectInput(mc, pos, slots, tank, false, Map.of(),
                    scenario.equals("reserved") ? Map.of(same, 1) : Map.of(), new MachineInputLoans());
            if (scenario.equals("noBulk") || scenario.equals("carried") || scenario.equals("default")) {
                assertNotNull(choice);
                assertEquals(scenario.equals("carried") ? 50_000 : 1000, choice.unitMb());
                return;
            }
            assertNull(choice);
            request.requestInput(pos, backing.getFluid());
            var fetch = request.fetch(mc, Map.of());
            assertNotNull(fetch);
            assertTrue(fetch.borrowingCarrier());
            assertEquals(scenario.equals("same") ? b : a, fetch.getChestPos());
            assertEquals(1, fetch.remainingUnits(scenario.equals("same") ? same : empty));
            var live = new ItemStack(item);
            assertEquals(!scenario.equals("same"), fetch.acceptsCarrier(live));
            item.fill(live, fluid(15_000), true);
            assertEquals(scenario.equals("same"), fetch.acceptsCarrier(live));
            item.fill(live, fluid(4_000_000), true);
            assertFalse(fetch.acceptsCarrier(live));
        } finally {
            RtsConfig.fluidCarrierOrder = saved;
            RtsConfig.preferredFluidContainer = preference;
        }
    }

    @ParameterizedTest @ValueSource(strings = {"spare", "active", "restore", "changed", "occupied", "unsafe", "wire", "full", "reorder"})
    void unrelatedInputsUseIdleLastResortAndReturnOnlyToTheOriginalEmptySlot(String scenario) throws Exception {
        var run = run(1);
        var loans = new MachineInputLoans();
        var old = new ItemStack(new Item(), 12);
        old.setTagCompound(new NBTTagCompound());
        old.getTagCompound().setString("grade", "10K");
        allowed = true;
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(old.getItem())).thenReturn("demo:coolant");
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(
                    same(player), any(ItemStack.class))).thenReturn(!scenario.equals("unsafe"));
            machine.setInventorySlotContents(0, old.copy());
            if (scenario.equals("wire")) {
                var wire = new ItemKey("demo:wire", 0, "wire", java.util.Set.of("wireGt01AnnealedCopper"));
                adapter.when(() -> ItemKeyAdapter.fromStack(machine.getStackInSlot(0))).thenReturn(wire);
                safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.navigationProtection(player))
                        .thenReturn(com.gtnhrts.world.HazardPolicy.UNPROTECTED);
            }
            if (scenario.equals("full")) for (int i = 0; i < 36; i++) bag.setInventorySlotContents(i, ingots.copy());
            if (scenario.equals("active")) gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
            var load = visit(run, Mode.LOAD_ONLY);
            load.withInputLoans(loans, () -> scenario.equals("spare"), Map::of);
            if (scenario.equals("unsafe")) {
                assertThrows(ClickReceipts.Hold.class, () -> finish(load));
                assertFalse(loans.pending());
                verifyNoInteractions(mc.playerController);
                return;
            }
            if (scenario.equals("spare") || scenario.equals("active") || scenario.equals("full")) {
                assertEquals(FAILED, finish(load));
                assertEquals(scenario.equals("full"), load.needsOldOutputSpace());
                assertEquals(!scenario.equals("full"), load.occupiedBeforeLoad());
                assertFalse(loans.pending());
                assertEquals(12, MachineTransfer.count(machine.getStackInSlot(0), old));
                verifyNoInteractions(mc.playerController);
                return;
            }
            assertEquals(DONE, finish(load), load.getFailureReason());
            assertTrue(loans.pending());
            assertTrue(loans.protects(old));
            assertEquals(12, loans.held(old));
            assertEquals(12, MachineTransfer.carried(bag, old));
            assertEquals(44, MachineTransfer.count(machine.getStackInSlot(0), ingots));
            var other = old.copy();
            other.getTagCompound().setString("grade", "60K");
            assertFalse(loans.protects(other));
            assertFalse(loans.latest().original(host, window.getSlot(1)));
            machine.setInventorySlotContents(0, scenario.equals("occupied") ? other : null);
            if (scenario.equals("changed")) {
                when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
                when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(mock(TileEntity.class));
            }
            player.openContainer = window;
            if (scenario.equals("reorder")) {
                loans.releaseForNextOrder();
                loans = new MachineInputLoans();
                run = run(1);
                bag.setInventorySlotContents(10, new ItemStack(ingots.getItem(), 44));
                var next = visit(run, Mode.LOAD_ONLY);
                next.withInputLoans(loans, () -> false, Map::of);
                assertEquals(DONE, finish(next), next::getFailureReason);
                assertEquals(12, loans.held(old));
                machine.setInventorySlotContents(0, null);
                player.openContainer = window;
            }
            var restore = visit(run, Mode.RESTORE_INPUT, "RETRIEVE_AND_CLEANUP");
            restore.withInputLoans(loans, () -> false, Map::of);
            boolean success = scenario.equals("restore") || scenario.equals("wire") || scenario.equals("reorder");
            assertEquals(success ? DONE : FAILED, finish(restore), restore.getFailureReason());
            assertEquals(success, restore.inputRestored());
            assertEquals(success ? 0 : 12, MachineTransfer.carried(bag, old));
            assertEquals(success ? 12 : 0, MachineTransfer.count(machine.getStackInSlot(0), old));
            if (!success) {
                assertFalse(restore.getFailureReason().isEmpty());
                try (var chat = mockStatic(com.gtnhrts.production.execution.TaskManager.class)) {
                    loans.finish(false, restore.getFailureReason());
                    chat.verify(() -> com.gtnhrts.production.execution.TaskManager.sendChat(contains(pos.toString())));
                }
                assertTrue(loans.protects(old));
                assertFalse(loans.pending());
            }
            assertNull(bag.getItemStack());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,true,false", "false,true,false", "true,false,false",
            "false,false,false", "false,true,true"})
    void conflictingTankReturnsOnlyTheLiquidTakenInAnEmptyCarrier(boolean topUp, boolean borrowed,
                                                                  boolean blocked) throws Exception {
        var run = run(1);
        var loans = new MachineInputLoans();
        var item = new DirectFluidInputTest.PortableTank();
        var carrier = new ItemStack(item);
        if (topUp) item.fill(carrier, fluid(20_000), true);
        bag.setInventorySlotContents(9, carrier);
        var backing = new FluidTank(50_000);
        backing.setFluid(fluid(50_000));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        var returns = new java.util.ArrayList<Integer>();
        if (borrowed) loans.borrow(carrier, result -> returns.add(result == null ? -1
                : item.getFluid(result) == null ? 0 : item.getFluid(result).amount));
        allowed = true;
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var registry = mockStatic(com.gtnhrts.world.StationRegistry.class);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("demo:portable_tank");
            var stores = mock(com.gtnhrts.world.StationRegistry.class);
            registry.when(com.gtnhrts.world.StationRegistry::get).thenReturn(stores);
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(
                    same(player), any(ItemStack.class))).thenReturn(true);
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(
                    same(player), any(ItemKey.class))).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenAnswer(call -> {
                var held = bag.getItemStack();
                if (backing.getFluidAmount() == 0) backing.setFluid(item.drain(held, 50_000, true));
                else {
                    assertEquals(50_000, item.fill(held, backing.getFluid(), true));
                    backing.setFluid(null);
                }
                tank.setValue(backing.getFluid(), false, false);
                return true;
            });
            var load = visit(run, Mode.LOAD_ONLY);
            load.withInputLoans(loans, () -> false, Map::of);
            assertEquals(DONE, finish(load), load.getFailureReason());
            assertEquals(0, backing.getFluidAmount());
            assertEquals(topUp ? 70_000 : 50_000, item.getFluid(bag.getStackInSlot(9)).amount);
            assertEquals(!topUp, loans.pending());
            assertTrue(loans.protects(bag.getStackInSlot(9)));
            assertEquals(!borrowed ? List.of() : topUp ? List.of(70_000) : List.of(-1), returns);
            if (topUp) return;
            assertEquals(50_000, loans.latest().liquid().amount);
            assertNotNull(MachineTransfer.Fluid.returnEmpty(loans.latest().sample(), loans.latest().liquid()));
            assertEquals(50_000, loans.latest().capacity());
            assertTrue(tank.getFilter().test(loans.latest().liquid()));
            assertEquals(50_000, backing.fill(loans.latest().liquid().copy(), false));
            machine.setInventorySlotContents(0, null);
            if (blocked) {
                backing.setFluid(fluid(1));
                tank.setValue(backing.getFluid(), false, false);
            }
            player.openContainer = window;
            var restore = visit(run, Mode.RESTORE_INPUT, "RETRIEVE_AND_CLEANUP");
            restore.withInputLoans(loans, () -> false, Map::of);
            assertEquals(blocked ? FAILED : DONE, finish(restore), restore.getFailureReason());
            assertEquals(!blocked, restore.inputRestored());
            assertEquals(blocked ? 1 : 50_000, backing.getFluidAmount());
            assertEquals(!borrowed ? List.of() : blocked ? List.of(-1) : List.of(-1, 0), returns);
            if (blocked) assertEquals(50_000, item.getFluid(bag.getStackInSlot(9)).amount);
            else assertNull(item.getFluid(bag.getStackInSlot(9)));
            assertNull(bag.getItemStack());
        }
    }

    @ParameterizedTest @EnumSource(value = Mode.class, names = {"RESTORE_TOOL", "RESTORE_INPUT"}, mode = EnumSource.Mode.EXCLUDE)
    void noFictitiousRunOrPowerDiagnosisWhenInputIsRejected(Mode mode) throws Exception {
        var run = run(1);
        var action = visit(run, mode);
        assertEquals(FAILED, finish(action));
        assertTrue(run.hasUntouchedInputs());
        assertEquals(0, run.emptyCollectVisits);
        assertEquals(44, bag.mainInventory[10].stackSize);
        assertNull(machine.getStackInSlot(0));
        assertEquals(mode != Mode.COLLECT_OR_TOPUP, action.canReassignBeforeLoad());
        assertTrue(action.getFailureReason().contains("0/44"), action.getFailureReason());
        assertTrue(action.getFailureReason().contains(pos.toString()));
        var report = TaskReport.problem(TaskReport.State.HELD, "", "", action.getFailureReason(), "");
        assertTrue(report.advice().contains("过滤") || report.advice().contains("filter"), report.advice());
        verifyNoInteractions(mc.playerController);
    }

    @Test void slowInputWindowReopensOnceAndLoadsOnlyTheUnconfirmedRemainder() throws Exception {
        var run = run(2);
        run.remainingItemsToLoad.put(key, 42);
        run.loadedOnce = true;
        run.collectedOutput = 1;
        ingots.stackSize = 42;
        var action = visit(run, Mode.LOAD_ONLY);
        doAnswer(call -> { player.openContainer = player.inventoryContainer; return null; }).when(player).closeScreen();
        try (var reopen = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
            assertEquals(pos, context.arguments().get(0));
            when(walk.tick(mc)).thenAnswer(call -> {
                verifyNoInteractions(mc.playerController);
                player.openContainer = window;
                allowed = true;
                return DONE;
            });
        })) {
            assertEquals(DONE, finish(action), action.getFailureReason());
            assertEquals(1, reopen.constructed().size());
        }
        assertEquals(1, run.collectedOutput);
        assertEquals(42, machine.getStackInSlot(0).stackSize);
        assertNull(bag.mainInventory[10]);
        assertTrue(run.getRemainingTopUpDeficits().isEmpty());
    }

    @ParameterizedTest @EnumSource(value = Mode.class, names = {"LOAD_ONLY", "COLLECT_OR_TOPUP"})
    void aDelayedSlotReceivesAllFortyFourExactlyOnceInTheSameVisit(Mode mode) throws Exception {
        var run = run(1);
        var action = visit(run, mode);
        for (int t = 0; t < 12; t++) assertEquals(RUNNING, action.tick(mc));
        verifyNoInteractions(mc.playerController);
        assertFalse(run.loadedOnce);
        allowed = true;
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertTrue(run.loadedOnce);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertEquals(44, machine.getStackInSlot(0).stackSize);
        assertNull(bag.mainInventory[10]);
        assertNull(bag.getItemStack());
        verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @ParameterizedTest @ValueSource(strings = {"spare", "mixed", "unsafe", "late", "sent", "exhausted"})
    void missingCursorBeforePourReselectsOnlySafeSpareAndNeverReplaysTankClick(String scenario) throws Exception {
        String name = "molten.energeticalloy";
        var key = ItemKey.fluid(name);
        var run = run(IngredientSpec.consumed(key, 144), Map.of(key, 144), 1);
        var action = visit(run, Mode.LOAD_ONLY);
        var liquid = mock(net.minecraftforge.fluids.FluidStack.class);
        liquid.amount = 144;
        when(liquid.getFluid()).thenReturn(new net.minecraftforge.fluids.Fluid(name));
        when(liquid.copy()).thenReturn(liquid);
        when(liquid.isFluidEqual(liquid)).thenReturn(true);
        class Cell extends DirectFluidInputTest.Cell {
            @Override public net.minecraftforge.fluids.FluidStack getFluid(ItemStack stack) {
                return stack.hasTagCompound() && stack.getTagCompound().getInteger("amount") > 0 ? liquid : null;
            }
            ItemStack full(int meta) {
                var stack = new ItemStack(this, 1, meta);
                stack.setTagCompound(new NBTTagCompound());
                stack.getTagCompound().setInteger("amount", 144);
                return stack;
            }
        }
        var ic2 = new Cell();
        var gtCell = new Cell();
        var source = ic2.full(0);
        var spare = gtCell.full(366);
        var tank = new FluidSlotSyncHandler(new FluidTank(4000)).canFillSlot(true).canDrainSlot(true);
        window.getSlot(17).putStack(source);
        bag.setInventorySlotContents(6, spare);
        var unsafe = gtCell.full(365);
        boolean mixed = scenario.equals("mixed");
        if (mixed) bag.setInventorySlotContents(9, unsafe);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(ic2)).thenReturn("IC2:itemFluidCell");
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(gtCell)).thenReturn("gregtech:gt.metaitem.99");
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(
                    same(player), any(ItemStack.class))).thenAnswer(call ->
                    !scenario.equals("unsafe") && call.getArgument(1) != unsafe);
            var move = new MachineTransfer.Fluid(mc, window, tank, source, liquid, key, null, 144, 1, true, false, false);
            assertEquals(1, move.before.original());
            assertEquals(mixed ? 432 : 288, move.before.fluidMb());
            move.origin = window.getSlot(17);
            move.origin.putStack(null);
            for (var entry : Map.of("fluid", move, "fluidTank", tank).entrySet()) {
                var field = MachineProcessAction.class.getDeclaredField(entry.getKey());
                field.setAccessible(true);
                field.set(action, entry.getValue());
            }
            if (scenario.equals("sent")) move.sent = 1;
            boolean exhausted = scenario.equals("exhausted");
            if (exhausted) {
                var field = MachineProcessAction.class.getDeclaredField("fluidRetries");
                field.setAccessible(true);
                field.setInt(action, 3);
            }
            for (int t = 0; t < 2; t++) assertEquals(RUNNING, action.tick(mc));
            verifyNoInteractions(mc.playerController);
            if (scenario.equals("unsafe") || exhausted) {
                for (int t = 0; t < 45 && action.tick(mc) == RUNNING; t++) {}
                assertFalse(action.hasPendingTransfer());
                assertEquals(144, run.remainingFluidsToLoad.get(key));
                verifyNoInteractions(mc.playerController);
                gui.verify(() -> FluidGuiHelper.clickFluidSlot(any(), anyBoolean()), never());
                return;
            }
            if (scenario.equals("sent")) {
                assertThrows(ClickReceipts.Hold.class, () -> {
                    for (int t = 0; t < 45; t++) action.tick(mc);
                });
                String detail = action.diagnosticDetail();
                assertTrue(detail.contains("cursor=empty"), detail);
                assertTrue(detail.contains("fluid.source=IC2:itemFluidCell@0x1(" + name + "=144L)"), detail);
                assertTrue(detail.contains("fluid.before=Containers[original=1"), detail);
                assertTrue(detail.contains("fluid.read(mc)=Containers[original=0"), detail);
                verifyNoInteractions(mc.playerController);
                gui.verify(() -> FluidGuiHelper.clickFluidSlot(any(), anyBoolean()), never());
                return;
            }
            boolean late = scenario.equals("late");
            if (late) bag.setItemStack(source);
            gui.when(() -> FluidGuiHelper.clickFluidSlot(eq(tank), anyBoolean())).thenAnswer(call -> {
                var cursor = bag.getItemStack();
                assertSame(late ? ic2 : gtCell, cursor.getItem());
                ((Cell) cursor.getItem()).drain(cursor, 144, true);
                return true;
            });
            for (int t = 0; t < 30 && run.remainingFluidsToLoad.get(key) > 0; t++) action.tick(mc);
            assertEquals(0, run.remainingFluidsToLoad.get(key), action::diagnosticDetail);
            assertEquals(144, run.getPouredInputFluidMb(name));
            assertNull(bag.getItemStack());
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(eq(tank), anyBoolean()), times(1));
            if (mixed) assertSame(unsafe, bag.mainInventory[9]);
            if (!late) assertEquals(0, move.sent);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"finish", "mold", "excess", "capacity", "disabled"})
    void controlledPourReturnsTheUntouchedCellBeforeReplanningOrStopping(String reason) throws Exception {
        var water = ItemKey.fluid("water");
        var run = run(IngredientSpec.consumed(water, 250), Map.of(water, 500), 2);
        var action = visit(run, Mode.FULL);
        var item = new DirectFluidInputTest.PortableTank();
        var cell = new ItemStack(item);
        item.fill(cell, fluid(1000), true);
        var source = window.getSlot(11);
        source.putStack(cell);
        var backing = new FluidTank(4000);
        backing.setFluid(fluid(250));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        var power = mock(BooleanSyncValue.class);
        boolean disabled = reason.equals("disabled");
        when(power.getBoolValue()).thenReturn(!disabled);
        try (var machine = mockStatic(MachineProcessAction.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            machine.when(() -> MachineProcessAction.powerSwitch(window)).thenReturn(power);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var move = new MachineTransfer.Fluid(mc, window, tank, cell, item.getFluid(cell), water,
                    null, 1000, 1, false, false, true);
            move.finishCell = reason.equals("finish") || disabled;
            move.canReturnCell = true;
            move.watchMold = reason.equals("mold");
            move.origin = source;
            for (var entry : Map.of("fluid", move, "fluidTank", tank).entrySet()) {
                var field = MachineProcessAction.class.getDeclaredField(entry.getKey());
                field.setAccessible(true);
                field.set(action, entry.getValue());
            }
            source.putStack(null);
            bag.setItemStack(cell);
            if (reason.equals("capacity")) backing.setCapacity(3000);
            else if (!disabled) {
                backing.setFluid(null);
                tank.setValue(null, false, false);
            }
            for (int i = 0; i < 12 && bag.getItemStack() != null; i++) assertEquals(RUNNING, action.tick(mc));
            assertNull(bag.getItemStack());
            assertEquals(1000, item.getFluid(source.getStack()).amount);
            assertEquals(0, move.sent);
            assertEquals(500, run.remainingFluidsToLoad.get(water));
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(any(), anyBoolean()), never());
            if (disabled) {
                assertEquals(FAILED, finish(action));
                assertNull(bag.getItemStack());
                return;
            }
            for (int i = 0; i < 20 && bag.getItemStack() == null; i++) assertEquals(RUNNING, action.tick(mc));
            assertFalse(run.lastFluidLoadStoppedByTankFull);
            assertSame(window, player.openContainer);
            assertNotNull(bag.getItemStack(), action::getFailureReason);
            assertEquals(1000, item.getFluid(bag.getItemStack()).amount);
        }
    }

    @Test void lastCellRunsDryBeforeStopAndCollectsTheFullFluidOutputWithoutTogglingPower() throws Exception {
        var water = ItemKey.fluid("water");
        var heater = WorldStation.gtMachine(pos, "gt.recipe.fluidheater", "Heater", 3, 0, -1);
        when(rules.canOperateDirectly(heater)).thenReturn(true);
        var recipe = new RecipeStep("heat", RecipeStep.Kind.GT_MACHINE, heater.machineId, 1, -1, 1,
                List.of(IngredientSpec.consumed(water, 250)), List.of(), false, water, 100, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, heater, 2, 200,
                Map.of(water, 500), List.of()), 0);
        run.outputBoxesChecked = true;
        var action = visit(run, Mode.FULL);
        var item = new DirectFluidInputTest.PortableTank();
        var cell = new ItemStack(item);
        item.fill(cell, fluid(1000), true);
        bag.setInventorySlotContents(9, cell);
        var input = new FluidSlotSyncHandler(new FluidTank(4000)).canDrainSlot(true).canFillSlot(true);
        var output = new FluidSlotSyncHandler(new FluidTank(4000)).canDrainSlot(true).canFillSlot(false);
        var power = mock(BooleanSyncValue.class);
        when(power.getBoolValue()).thenReturn(true);
        try (var machine = mockStatic(MachineProcessAction.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            machine.when(() -> MachineProcessAction.powerSwitch(window)).thenReturn(power);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(input, output));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(eq(input), eq(true))).thenAnswer(call -> {
                item.drain(bag.getItemStack(), 1000, true);
                output.setValue(fluid(400), false, false);
                return true;
            });
            gui.when(() -> FluidGuiHelper.clickFluidSlot(eq(output), eq(false))).thenAnswer(call -> {
                assertNotNull(run.castingSwitch);
                item.fill(bag.getItemStack(), output.getValue(), true);
                output.setValue(null, false, false);
                return true;
            });
            assertEquals(DONE, finish(action), action::getFailureReason);
            assertNull(run.castingSwitch);
            assertEquals(0, run.borrowedMb);
            assertEquals(400, run.collectedOutput);
            assertEquals(2, run.extraFluidBatches());
            assertNull(bag.getItemStack());
            verify(power, never()).setBoolValue(anyBoolean());
        }
    }

    @Test void preloadedPartialBatchIsNotDoubleCountedOrReassigned() throws Exception {
        var run = run(2);
        machine.setInventorySlotContents(0, new ItemStack(ingots.getItem(), 1));
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(FAILED, finish(action));
        assertEquals(43, run.remainingItemsToLoad.get(key));
        assertFalse(action.canReassignBeforeLoad());
        assertTrue(action.getFailureReason().contains("1/44"), action.getFailureReason());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void hammerConsumesThreeBetweenTwelveAndSix(boolean reopen) throws Exception {
        allowed = true;
        ingots.stackSize = 26;
        var run = run(IngredientSpec.consumed(key, 3), Map.of(key, 18), 6);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int t = 0; t < 40 && machine.getStackInSlot(0) == null; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(12, machine.getStackInSlot(0).stackSize);
        assertNull(bag.getItemStack());
        machine.decrStackSize(0, 3);
        if (reopen) {
            assertTrue(action.tryAcceptBeforeWindowLoss(mc));
            var reconcile = MachineProcessAction.class.getDeclaredMethod("reconcileReopened", Minecraft.class, Container.class);
            reconcile.setAccessible(true);
            assertEquals(true, reconcile.invoke(action, mc, window));
            assertEquals(6, run.remainingItemsToLoad.get(key));
        }
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertEquals(15, machine.getStackInSlot(0).stackSize);
        assertEquals(8, bag.mainInventory[10].stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void busDriftReturnsToTheBagAndNeverTopsOffBeyondThePortQuota() {
        allowed = true;
        ingots.stackSize = 64;
        var input = window.getSlot(0);
        var source = window.getSlot(12);
        var clicks = new com.gtnhrts.interaction.click.GuiClickDriver();
        var retries = new com.gtnhrts.interaction.click.GuiClickDriver.SplitRetries();
        for (int attempt = 0; attempt < 4; attempt++) {
            input.putStack(new ItemStack(ingots.getItem(), 26));
            clicks.enqueueBusInput(window, source, input, 38);
            assertTrue(clicks.tick(mc));
            machine.decrStackSize(0, 1);
            for (int t = 0; t < 10 && !clicks.inputDrift(); t++) clicks.tick(mc);
            assertTrue(clicks.inputDrift());
            for (int t = 0; t < 10 && !clicks.returnInput(mc, window, source); t++) {}
            assertNull(bag.getItemStack());
            assertEquals(64, source.getStack().stackSize);
            assertEquals(25, input.getStack().stackSize);
            clicks.clear();
            if (attempt == 3) assertThrows(com.gtnhrts.interaction.click.ClickReceipts.Hold.class,
                    () -> retries.retry("bus"));
            else retries.retry("bus");
        }
        clicks.enqueueBusInput(window, source, input, 38);
        for (int t = 0; t < 100 && !clicks.isIdle(); t++) clicks.tick(mc);
        assertFalse(clicks.inputDrift());
        assertEquals(63, input.getStack().stackSize);
        assertEquals(26, source.getStack().stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void fastFurnaceOutputConfirmsSpentInputButNeverCountsOldProductsOrUntouchedStock() {
        ingots.stackSize = 10;
        var slot = window.getSlot(0);
        var move = new MachineTransfer.Solid(bag, MachineTransfer.Kind.INPUT, slot, ingots, key, 10, 0);
        move.productBefore = 2;
        move.attempted = true;
        assertEquals(0, move.processedOnReopen(bag, slot, 12, 1, 1));
        bag.mainInventory[10] = null;
        assertEquals(0, move.processedOnReopen(bag, slot, 2, 1, 1));
        assertEquals(0, move.processedOnReopen(bag, slot, 10, 1, 1));
        assertEquals(10, move.processedOnReopen(bag, slot, 12, 1, 1));
    }

    @Test void rejectedBeforeSendLeavesOnlyTheConfirmedPrefixForReconciliation() {
        allowed = true;
        ingots.stackSize = 26;
        var clicks = new com.gtnhrts.interaction.click.GuiClickDriver();
        var input = window.getSlot(0);
        var move = new MachineTransfer.Solid(bag, MachineTransfer.Kind.INPUT, input, ingots, key, 18, 0);
        clicks.enqueueMachineInput(window, window.getSlot(12), input, 18);
        for (int i = 0; i < 40 && !input.getHasStack(); i++) {
            move.accepted();
            move.dispatch(mc, window, clicks);
        }
        assertEquals(12, input.getStack().stackSize);
        machine.decrStackSize(0, 3);
        assertEquals(0, move.receivedOnReopen(bag, input));
        move.accepted();
        long sent = clicks.dispatchCount();
        bag.mainInventory[10].stackSize--;
        clicks.setCooldown(0);
        move.dispatch(mc, window, clicks);
        assertTrue(clicks.inputDrift());
        assertEquals(sent, clicks.dispatchCount());
        assertFalse(clicks.hasQueuedOps());
        assertEquals(0, move.receivedOnReopen(bag, input));
        bag.mainInventory[10].stackSize++;
        assertEquals(12, move.receivedOnReopen(bag, input));
    }

    @Test void aCompatibleSecondStackCanTopUpWithoutSwappingAnIncompatibleFirstStack() throws Exception {
        var run = run(2);
        allowed = true;
        machine.setInventorySlotContents(0, new ItemStack(ingots.getItem(), 1));
        ingots.setTagCompound(new NBTTagCompound());
        ingots.getTagCompound().setString("owner", "keep this stack");
        assertTrue(ItemKeyAdapter.stackMatches(ingots, key));
        bag.setInventorySlotContents(11, new ItemStack(ingots.getItem(), 43));
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertSame(ingots, bag.mainInventory[10]);
        assertNull(bag.mainInventory[11]);
        assertEquals(44, machine.getStackInSlot(0).stackSize);
        assertNull(machine.getStackInSlot(0).getTagCompound());
        assertEquals(0, run.remainingItemsToLoad.get(key));
    }

    @Test void boundMachinesCannotBeReroutedEvenWhenNoItemsWereMoved() throws Exception {
        var run = run(1);
        run.boundLine = ProductionLine.singleMachineProxy("bound", "line", pos, List.of(), List.of(), null);
        when(rules.isLinePermitted(run.boundLine)).thenReturn(true);
        when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(FAILED, finish(action));
        assertTrue(action.getFailureReason().contains("0/44"), action.getFailureReason());
        assertFalse(action.canReassignBeforeLoad());
        verifyNoInteractions(mc.playerController);
    }

    @Test void aFullFirstBatchCanWorkWhileTheOtherBatchesWaitForRoom() throws Exception {
        var run = run(2);
        machine.setInventorySlotContents(0, new ItemStack(ingots.getItem(), 2));
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertTrue(run.loadedOnce);
        assertEquals(42, run.remainingItemsToLoad.get(key));
    }

    @Test void anAlternativeAlreadyInTheMachineCountsTowardTheSameBatch() throws Exception {
        var other = ItemKey.of("test:alternative");
        var run = run(IngredientSpec.consumedAny(List.of(key, other), 2, "ingot"),
                Map.of(key, 42, other, 2), 22);
        run.remainingItemsToLoad.put(other, 0);
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertTrue(run.loadedOnce);
    }

    @Test void afterTheFirstBatchOnlyTheMissingRemainderIsConsidered() throws Exception {
        var run = run(2);
        run.loadedOnce = true;
        run.collectedOutput = 1;
        run.remainingItemsToLoad.put(key, 42);
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(FAILED, finish(action));
        assertTrue(action.getFailureReason().contains("2/44"), action.getFailureReason());
        assertFalse(action.canReassignBeforeLoad());
        assertEquals(1, run.collectedOutput);
    }

    @ParameterizedTest @EnumSource(value = Mode.class, names = {"LOAD_ONLY", "FULL"})
    void partialStockGoesBackForResupplyWithoutClaimingACompleteBatch(Mode mode) throws Exception {
        var run = run(2);
        allowed = true;
        ingots.stackSize = 1;
        var action = visit(run, mode);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertEquals(43, run.remainingItemsToLoad.get(key));
        assertFalse(run.loadedOnce);
        assertEquals(1, machine.getStackInSlot(0).stackSize);
        assertTrue(action.mayHaveInputsInMachine());
        assertFalse(action.canReassignBeforeLoad());
        assertTrue(ProductionJob.shouldPromoteIncompleteInlineMachineRun(run));
        assertEquals(Map.of(key, 43), run.getRemainingTopUpDeficits());
        bag.setInventorySlotContents(10, new ItemStack(ingots.getItem(), 43));
        var refill = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(DONE, finish(refill), refill.getFailureReason());
        assertTrue(run.loadedOnce);
        assertEquals(44, machine.getStackInSlot(0).stackSize);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertNull(bag.mainInventory[10]);
    }

    @Test void aShortJobWithOneFullBatchAlsoFetchesTheRemainderInsteadOfPausing() throws Exception {
        var run = run(2);
        allowed = true;
        ingots.stackSize = 2;
        var action = visit(run, Mode.FULL);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertTrue(run.loadedOnce);
        assertFalse(run.isComplete());
        assertTrue(ProductionJob.shouldPromoteIncompleteInlineMachineRun(run));
        assertEquals(Map.of(key, 42), run.getRemainingTopUpDeficits());
        assertEquals(2, machine.getStackInSlot(0).stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void missingSuppliesOnRevisitReturnOnlyUnloadedMaterialsToDispatch() throws Exception {
        var run = run(2);
        run.loadedOnce = true;
        run.collectedOutput = 1;
        run.remainingItemsToLoad.put(key, 42);
        run.emptyCollectVisits = 3;
        bag.setInventorySlotContents(10, null);
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertTrue(run.waitingForInput());
        assertEquals(1, run.collectedOutput);
        assertEquals(Map.of(key, 42), run.getRemainingTopUpDeficits());
        assertEquals(0, run.emptyCollectVisits);
        verifyNoInteractions(mc.playerController);
    }

    @Test void losingPermissionWhileWaitingCancelsBeforeAnyClick() throws Exception {
        var action = visit(run(1), Mode.LOAD_ONLY);
        assertEquals(RUNNING, action.tick(mc));
        when(rules.canOperateDirectly(station)).thenReturn(false);
        when(rules.stationAccess(station, null)).thenReturn(StorageAccessConfig.Access.MACHINE_DENIED);
        allowed = true;
        assertEquals(FAILED, action.tick(mc));
        assertFalse(action.canReassignBeforeLoad());
        verifyNoInteractions(mc.playerController);
    }

    @Test void transientStationRefreshRechecksPermissionWithoutSendingAnyClicks() throws Exception {
        var action = visit(run(1), Mode.LOAD_ONLY);
        when(rules.canOperateDirectly(station)).thenReturn(false, true);
        when(rules.stationAccess(station, null)).thenReturn(StorageAccessConfig.Access.UNKNOWN);
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(RUNNING, action.tick(mc));
        verifyNoInteractions(mc.playerController);
    }

    private ActiveMachineRun rods(int batches) {
        allowed = true;
        ingots.stackSize = batches * 4;
        return run(IngredientSpec.consumed(key, 4), Map.of(key, ingots.stackSize), batches);
    }

    private void awaitLoad(MachineProcessAction action, ActiveMachineRun run) {
        for (int tick = 0; !run.loadedOnce && tick < 40; tick++) assertEquals(RUNNING, action.tick(mc));
        assertTrue(run.loadedOnce, action.diagnosticDetail());
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertNull(bag.mainInventory[10]);
        assertNull(bag.getItemStack());
    }

    private void correct(int inMachine, int carried) {
        machine.setInventorySlotContents(0, inMachine == 0 ? null : new ItemStack(ingots.getItem(), inMachine));
        bag.setInventorySlotContents(11, carried == 0 ? null : new ItemStack(ingots.getItem(), carried));
    }

    private IntegratedMachineSync.Request snapshot(MockedStatic<IntegratedMachineSync> sync, Runnable apply) {
        var request = mock(IntegratedMachineSync.Request.class);
        sync.when(() -> IntegratedMachineSync.request(mc, window)).thenReturn(request);
        when(request.poll(mc)).thenReturn(IntegratedMachineSync.Status.WAITING).thenAnswer(call -> {
            apply.run();
            return IntegratedMachineSync.Status.APPLIED;
        });
        return request;
    }

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void acceptedButSilentDepositOnlyReplacesTheMissingRod(int collected) throws Exception {
        var run = rods(1 + collected);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        if (collected > 0) {
            gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
            assertEquals(RUNNING, action.tick(mc));
            gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(false);
        }
        run.collectedOutput = collected;
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> correct(3, 1));
            for (int tick = 0; tick < 110; tick++) assertEquals(RUNNING, action.tick(mc));
            sync.verify(() -> IntegratedMachineSync.request(mc, window), times(1));
        }
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertEquals(collected, run.collectedOutput);
        assertNull(bag.mainInventory[11]);
        assertNull(bag.getItemStack());
        assertEquals(0, run.remainingItemsToLoad.get(key));
        verify(mc.playerController, times(4)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void serverCorrectsBeforeThePredictedDepositSettles() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int t = 0; machine.getStackInSlot(0) == null && t < 20; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertEquals(4, run.remainingItemsToLoad.get(key));
        correct(3, 1);
        assertEquals(DONE, finish(action));
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertNull(bag.mainInventory[11]);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        verify(mc.playerController, times(4)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @ParameterizedTest @ValueSource(ints = {1, 5, 10})
    void consumingAnItemWhileTheDepositIsSettlingIsNotAShortDelivery(int runningTicks) throws Exception {
        allowed = true;
        ingots.stackSize = 4;
        var run = run(IngredientSpec.consumed(key, 1), Map.of(key, 4), 4);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int t = 0; machine.getStackInSlot(0) == null && t < 20; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        // The first item was consumed while we picked up a matching one. The machine
        // is still processing it when we first look and briefly stops afterwards.
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
        correct(3, 1);
        var status = RUNNING;
        for (int t = 0; t < 60 && status == RUNNING; t++) {
            if (t == runningTicks) gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(false);
            status = action.tick(mc);
        }
        assertEquals(DONE, status);
        assertTrue(run.everSawActivity);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertEquals(0, run.collectedOutput);
        assertEquals(3, machine.getStackInSlot(0).stackSize);
        assertEquals(1, bag.mainInventory[11].stackSize);
        verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void aBriefStartDuringConfirmationRequiresAReceivedBatchBeforeTopUp(int received) throws Exception {
        var run = rods(2);
        var action = visit(run, Mode.FULL);
        for (int t = 0; machine.getStackInSlot(0) == null && t < 20; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(8, machine.getStackInSlot(0).stackSize);
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
        correct(4, 0);
        assertEquals(RUNNING, action.tick(mc));
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(false);
        awaitLoad(action, run);
        assertTrue(run.everSawActivity);
        run.collectedOutput = received;
        int carried = received == 1 ? 1 : 5;
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> correct(3, carried));
            for (int t = 0; t < 90; t++) assertEquals(RUNNING, action.tick(mc));
            sync.verify(() -> IntegratedMachineSync.request(mc, window), times(1));
        }
        assertEquals(3 + received, machine.getStackInSlot(0).stackSize);
        if (received == 1) assertNull(bag.mainInventory[11]);
        else assertEquals(carried, bag.mainInventory[11].stackSize);
        assertEquals(received, run.collectedOutput);
        verify(mc.playerController, times(2 + 2 * received)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void anEarlyBagOnlyCorrectionWaitsForTheOriginalMachineBeforeToppingUp() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int t = 0; machine.getStackInSlot(0) == null && t < 20; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        correct(4, 1);
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> {
                verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
                correct(3, 1);
            });
            assertEquals(DONE, finish(action), action.getFailureReason());
            sync.verify(() -> IntegratedMachineSync.request(mc, window), times(1));
        }
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertNull(bag.mainInventory[11]);
        verify(mc.playerController, times(4)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void asynchronousVisitReconcilesThePreviousLoadBeforeAnotherEmptyVisit() throws Exception {
        var run = rods(1);
        assertEquals(DONE, finish(visit(run, Mode.LOAD_ONLY)));
        correct(3, 1);
        run.emptyCollectVisits = 3;
        var revisit = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(DONE, finish(revisit), revisit.getFailureReason());
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertNull(bag.mainInventory[11]);
        assertEquals(0, run.emptyCollectVisits);
        assertEquals(0, run.remainingItemsToLoad.get(key));
    }

    @ParameterizedTest @ValueSource(strings = {"consumed", "oneSide", "added", "extra", "changedBag",
            "changedSlot", "noPower", "invalid", "processing", "unrelatedReceipt"})
    void neverRetryAnUnprovenDeposit(String reason) throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            var request = snapshot(sync, () -> {
                switch (reason) {
                    case "consumed" -> correct(0, 0);
                    case "oneSide" -> correct(3, 0);
                    case "added" -> correct(4, 1);
                    case "extra" -> correct(3, 2);
                    case "changedBag" -> {
                        correct(3, 1);
                        bag.mainInventory[11].setTagCompound(new NBTTagCompound());
                    }
                    case "changedSlot" -> {
                        correct(3, 1);
                        machine.getStackInSlot(0).setTagCompound(new NBTTagCompound());
                    }
                    case "processing" -> {
                        correct(3, 1);
                        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
                    }
                    case "unrelatedReceipt" -> {
                        correct(3, 1);
                        run.remainingItemsToLoad.put(key, 2);
                        bag.mainInventory[11] = null;
                    }
                    case "noPower" -> { /* inputs still in the machine */ }
                    default -> fail(reason);
                }
            });
            if (reason.equals("invalid"))
                doReturn(IntegratedMachineSync.Status.INVALID).when(request).poll(mc);
            if (reason.equals("unrelatedReceipt")) {
                assertEquals(DONE, finish(action));
                assertEquals(2, run.remainingItemsToLoad.get(key), "preserve the live resupply request");
            } else {
                for (int t = 0; t < 125; t++) assertEquals(RUNNING, action.tick(mc));
            }
            sync.verify(() -> IntegratedMachineSync.request(mc, window), times(1));
        }
        verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
        if (!reason.equals("unrelatedReceipt")) verify(player, never()).closeScreen();
        assertNull(bag.getItemStack());
    }

    @Test void aWorkingMachineNeverRequestsARefresh() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        correct(0, 0);
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            for (int t = 0; t < 125; t++) assertEquals(RUNNING, action.tick(mc));
            sync.verifyNoInteractions();
        }
        verify(player, never()).closeScreen();
        verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void multiplayerRefreshesTheOriginalMachineJustOnce() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        doAnswer(invocation -> {
            player.openContainer = null;
            return null;
        }).when(player).closeScreen();
        for (int t = 0; t < 90 && player.openContainer != null; t++) assertEquals(RUNNING, action.tick(mc));
        verify(player, times(1)).closeScreen();
        var walk = mock(WalkAndOpenAction.class);
        var field = MachineProcessAction.class.getDeclaredField("walkAction");
        field.setAccessible(true);
        field.set(action, walk);
        when(walk.tick(mc)).thenAnswer(invocation -> {
            player.openContainer = window;
            window.windowId = 6;
            return DONE;
        });
        when(mc.playerController.windowClick(eq(6), anyInt(), anyInt(), anyInt(), same(player)))
                .thenAnswer(call -> window.slotClick(call.getArgument(1), call.getArgument(2), call.getArgument(3), player));
        for (int t = 0; t < 6; t++) assertEquals(RUNNING, action.tick(mc));
        verify(mc.playerController, never()).windowClick(eq(6), anyInt(), anyInt(), anyInt(), same(player));
        correct(3, 1);
        ChestWindowSync.applied(window, 6, window.inventorySlots.size());
        for (int t = 0; t < 110; t++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(4, machine.getStackInSlot(0).stackSize);
        assertNull(bag.mainInventory[11]);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        verify(mc.playerController, times(2)).windowClick(eq(6), anyInt(), anyInt(), anyInt(), same(player));
        verify(player, times(1)).closeScreen();
    }

    @Test void aHiddenRemainderOnTheCursorIsReturnedBeforeFeedingIt() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        ClickReceipts receipts = ClickReceipts.live();
        short[] id = {0};
        when(mc.playerController.windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player)))
                .thenAnswer(call -> {
                    int slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
                    var result = window.slotClick(slot, button, mode, player);
                    receipts.sent(link, 5, slot, button, mode, ++id[0]);
                    return result;
                });
        receipts.reset();
        ClickReceipts.enterDispatch();
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> {
                correct(3, 0);
                bag.setItemStack(new ItemStack(ingots.getItem(), 1));
            });
            short confirmed = 0;
            for (int t = 0; t < 100; t++) {
                assertEquals(RUNNING, action.tick(mc));
                if (receipts.unsettled()) {
                    while (confirmed < id[0]) receipts.confirmed(link, 5, ++confirmed, true);
                    assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 5));
                    receipts.reset();
                }
            }
            assertEquals(3, id[0], "return once, then pick up and insert one item");
            assertEquals(4, machine.getStackInSlot(0).stackSize);
            assertNull(bag.getItemStack());
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }

    private ProductionJob currentJob(MachineProcessAction action) throws Exception {
        var stage = action.getRun().stage;
        var job = new ProductionJob(ProductionPlan.ok(stage.recipe.primaryOutput, stage.expectedOutputCount,
                List.of(stage), Map.of(), Map.of(), null));
        var step = ProductionJob.class.getDeclaredField("activeStep");
        step.setAccessible(true);
        step.set(job, action);
        var index = ProductionJob.class.getDeclaredField("activeStepStageIdx");
        index.setAccessible(true);
        index.set(job, 0);
        return job;
    }

    @ParameterizedTest @ValueSource(ints = {0, 3})
    void pickedUpMaterialsAfterRunningAndPausingDoNotProveTheMachineReturnedThem(int left) throws Exception {
        allowed = true;
        ingots.stackSize = 4;
        var run = run(IngredientSpec.consumed(key, 1), Map.of(key, 4), 4);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(true);
        assertEquals(RUNNING, action.tick(mc));
        assertTrue(run.everSawActivity);
        var job = currentJob(action);
        job.pauseByUser(mc);
        assertTrue(job.isUserPaused());
        // A pipe took all output. Meanwhile the player picked up identical material.
        gt.when(() -> GtMachineInspector.isMachineActive(host)).thenReturn(false);
        correct(left, 4 - left);
        for (int t = 0; t < 30; t++) job.tick(mc);
        assertTrue(job.isUserPaused());
        job.resumeFromPause();
        player.openContainer = window;
        var revisit = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(DONE, finish(revisit));
        assertEquals(4 - left, bag.mainInventory[11].stackSize);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertEquals(0, run.collectedOutput);
        verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void manualPauseFreezesAnOutstandingRefresh() throws Exception {
        var run = rods(1);
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        var job = currentJob(action);
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            var request = snapshot(sync, () -> correct(3, 1));
            for (int t = 0; t < 80 && !action.hasPendingTransfer(); t++) assertEquals(RUNNING, action.tick(mc));
            assertTrue(action.hasPendingTransfer());
            job.pauseByUser(mc);
            for (int t = 0; t < 60; t++) job.tick(mc);
            assertTrue(job.isUserPaused());
            verify(request, never()).poll(mc);
            verify(mc.playerController, times(2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
            job.resumeFromPause();
            for (int t = 0; t < 30; t++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(4, machine.getStackInSlot(0).stackSize);
            assertNull(bag.mainInventory[11]);
            verify(mc.playerController, times(4)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
        }
    }

    @Test void anOutputRevealedByRefreshIsCollectedBeforeConsideringMoreInput() throws Exception {
        allowed = true;
        ingots.stackSize = 4;
        var frame = new ItemStack(ingots.getItem(), 1, 263);
        var recipe = new RecipeStep("assembler", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler", 1, -1, 20,
                List.of(IngredientSpec.consumed(key, 4)), List.of(), false, ItemKeyAdapter.fromStack(frame), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1,
                Map.of(key, 4), List.of()), 0);
        run.outputBoxesChecked = true;
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> {
                correct(0, 0);
                machine.setInventorySlotContents(1, frame.copy());
            });
            assertEquals(DONE, finish(action), action.getFailureReason());
            sync.verify(() -> IntegratedMachineSync.request(mc, window), times(1));
        }
        assertEquals(1, run.collectedOutput);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertNull(machine.getStackInSlot(0));
        assertNull(machine.getStackInSlot(1));
        assertNull(bag.getItemStack());
        assertEquals(1, Arrays.stream(bag.mainInventory).mapToInt(s -> MachineTransfer.count(s, frame)).sum());
        verify(mc.playerController, times(3)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @Test void laterIngredientsDoNotEraseTheShortFirstDeposit() throws Exception {
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 2, 2, 0, -1, -1));
        allowed = true;
        ingots.stackSize = 4;
        ItemStack bolts = new ItemStack(ingots.getItem(), 2, 73);
        ItemKey bolt = ItemKeyAdapter.fromStack(bolts);
        bag.setInventorySlotContents(12, bolts);
        var recipe = new RecipeStep("assembler", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler", 1, -1, 20,
                List.of(IngredientSpec.consumed(key, 4), IngredientSpec.consumed(bolt, 2)),
                List.of(), false, ItemKey.of("demo:frame"), 1, List.of());
        var needs = new java.util.LinkedHashMap<ItemKey, Integer>();
        needs.put(key, 4);
        needs.put(bolt, 2);
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1,
                needs, List.of()), 0);
        run.outputBoxesChecked = true;
        var action = visit(run, Mode.FULL);
        awaitLoad(action, run);
        assertEquals(4, MachineTransfer.count(machine.getStackInSlot(0), ingots));
        assertEquals(2, MachineTransfer.count(machine.getStackInSlot(1), bolts));
        var named = new ItemStack(ingots.getItem(), 1);
        named.setTagCompound(new NBTTagCompound());
        named.getTagCompound().setString("owner", "different");
        try (var sync = mockStatic(IntegratedMachineSync.class)) {
            snapshot(sync, () -> {
                correct(3, 1);
                bag.setInventorySlotContents(9, named);
            });
            for (int tick = 0; tick < 95; tick++) assertEquals(RUNNING, action.tick(mc));
        }
        assertSame(named, bag.mainInventory[9]);
        assertNull(bag.mainInventory[11]);
        assertEquals(4, MachineTransfer.count(machine.getStackInSlot(0), ingots));
        assertEquals(2, MachineTransfer.count(machine.getStackInSlot(1), bolts));
        assertNull(bag.getItemStack());
        verify(mc.playerController, times(6)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,0", "true,0", "false,3", "true,3"})
    void confirmedTopOffReturnsFourteenInsteadOfTwenty(boolean reopen, int consumedDuringPickup) throws Exception {
        allowed = true;
        ingots.stackSize = 64;
        correct(20, 0);
        int need = reopen ? 44 : 64;
        var run = run(IngredientSpec.consumed(key, 1), Map.of(key, need + 20), need + 20);
        var action = visit(run, Mode.LOAD_ONLY);
        var receipts = ClickReceipts.live();
        receipts.reset();
        ClickReceipts.enterDispatch();
        short[] sent = {0};
        try {
            when(mc.playerController.windowClick(eq(5), anyInt(), eq(0), eq(0), same(player))).thenAnswer(call -> {
                int slot = call.getArgument(1);
                var result = window.slotClick(slot, 0, 0, player);
                if (sent[0] == 0 && consumedDuringPickup > 0) machine.decrStackSize(0, consumedDuringPickup);
                receipts.sent(link, 5, slot, 0, 0, ++sent[0]);
                return result;
            });
            for (int i = 0; i < 20 && sent[0] == 0; i++) assertEquals(RUNNING, action.tick(mc));
            assertEquals(3, sent[0]);
            assertEquals(64, machine.getStackInSlot(0).stackSize);
            assertEquals(20 - consumedDuringPickup, bag.mainInventory[10].stackSize);
            assertNull(bag.getItemStack());
            for (short tx = 1; tx <= 3; tx++) receipts.confirmed(link, 5, tx, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 5));
            receipts.reset();
            bag.mainInventory[10].stackSize = 14;
            assertEquals(need, run.remainingItemsToLoad.get(key));
            if (reopen) {
                assertTrue(action.tryAcceptBeforeWindowLoss(mc));
                machine.decrStackSize(0, 64);
                var reopened = new Container() {
                    {
                        addSlotToContainer(new Slot(machine, 0, 0, 0));
                        addSlotToContainer(new Slot(machine, 1, 0, 0));
                        for (int n = 0; n < 36; n++) addSlotToContainer(new Slot(bag, n, 0, 0));
                    }
                    @Override public boolean canInteractWith(EntityPlayer player) { return true; }
                };
                reopened.windowId = 6;
                player.openContainer = reopened;
                var reconcile = MachineProcessAction.class.getDeclaredMethod("reconcileReopened", Minecraft.class, Container.class);
                reconcile.setAccessible(true);
                assertEquals(true, reconcile.invoke(action, mc, reopened));
            } else {
                for (int i = 0; i < 5 && run.remainingItemsToLoad.get(key) == need; i++) action.tick(mc);
            }
            assertEquals(Math.max(0, need - 50), run.remainingItemsToLoad.get(key));
            assertEquals(3, sent[0]);
            assertNull(bag.getItemStack());
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }

    @ParameterizedTest @ValueSource(strings = {"cursor", "bag", "reopen", "dispatch"})
    void topOffAccountsForConsumptionBothBeforeAndDuringPlacement(String timing) {
        allowed = true;
        ingots.stackSize = 64;
        correct(20, 0);
        var input = window.getSlot(0);
        var source = window.getSlot(12);
        var clicks = new GuiClickDriver();
        var move = new MachineTransfer.Solid(bag, MachineTransfer.Kind.INPUT, input, ingots, key, 44, 0);
        clicks.enqueueMachineInput(window, source, input, 44);
        move.dispatch(mc, window, clicks);
        assertEquals(64, bag.getItemStack().stackSize);
        machine.decrStackSize(0, 3);
        if (timing.equals("dispatch")) {
            doAnswer(call -> {
                var result = window.slotClick(0, 0, 0, player);
                bag.getItemStack().stackSize -= 4;
                return result;
            }).when(mc.playerController).windowClick(eq(5), eq(0), eq(0), eq(0), same(player));
        }
        move.accepted();
        move.dispatch(mc, window, clicks);
        assertEquals(3, clicks.extraInput());
        assertEquals(64, clicks.topUpLimit());
        assertEquals(47, move.witnessed());
        if (timing.equals("cursor")) bag.getItemStack().stackSize -= 4;
        for (int i = 0; i < 10 && !clicks.isIdle(); i++) {
            move.accepted();
            move.dispatch(mc, window, clicks);
        }
        if (clicks.inputDrift()) assertFalse(clicks.returnInput(mc, window, source));
        assertNull(bag.getItemStack());
        if (timing.equals("bag") || timing.equals("reopen")) source.getStack().stackSize -= 4;
        assertEquals(13, source.getStack().stackSize);
        move.accepted();
        if (timing.equals("reopen")) {
            machine.decrStackSize(0, 64);
            clicks.clear();
            assertEquals(51, move.receivedOnReopen(bag, new Slot(machine, 0, 0, 0)));
        } else assertEquals(51, move.received(bag, input));
    }

    @Test void extraInputNeedsConfirmationAnEmptyCursorAndTheSameMaterial() {
        allowed = true;
        ingots.stackSize = 64;
        correct(20, 0);
        var input = window.getSlot(0);
        var clicks = new GuiClickDriver();
        var move = new MachineTransfer.Solid(bag, MachineTransfer.Kind.INPUT, input, ingots, key, 44, 0);
        clicks.enqueueMachineInput(window, window.getSlot(12), input, 44);
        for (int i = 0; i < 20 && clicks.hasQueuedOps(); i++) {
            move.accepted();
            move.dispatch(mc, window, clicks);
        }
        assertEquals(44, move.witnessed());
        bag.mainInventory[10].stackSize = 14;
        assertEquals(0, move.receivedOnReopen(bag, input));
        move.accepted();
        assertEquals(50, move.received(bag, input));
        bag.setItemStack(new ItemStack(new Item()));
        assertEquals(0, move.received(bag, input));
        bag.setItemStack(null);
        input.putStack(new ItemStack(new Item(), 64));
        assertEquals(0, move.receivedOnReopen(bag, input));
    }

    @ParameterizedTest @ValueSource(ints = {1, 21})
    void hammerConsumesDuringTopOffAndReturnsOnlyActualRemainder(int eaten) throws Exception {
        allowed = true;
        ingots.stackSize = 64;
        correct(21, 0);
        var run = run(IngredientSpec.consumed(key, 1), Map.of(key, 85), 85);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int i = 0; i < 20 && bag.getItemStack() == null; i++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(64, bag.getItemStack().stackSize);
        machine.decrStackSize(0, eaten);
        assertEquals(RUNNING, action.tick(mc));
        assertEquals(64, machine.getStackInSlot(0).stackSize);
        if (eaten == 1) assertEquals(20, bag.getItemStack().stackSize);
        else assertNull(bag.getItemStack());
        for (int i = 0; i < 15 && run.remainingItemsToLoad.get(key) == 64; i++) action.tick(mc);
        assertEquals(21 - eaten, run.remainingItemsToLoad.get(key));
        assertEquals(21 - eaten, MachineTransfer.count(bag.mainInventory[10], ingots));
        assertNull(bag.getItemStack());
        verify(mc.playerController, times(eaten == 1 ? 3 : 2)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
    }

    @ParameterizedTest @ValueSource(strings = {"pipe", "cursor", "source", "full", "window", "repeated"})
    void inputDriftReturnsBeforeReadingFreshSlots(String change) throws Exception {
        allowed = true;
        var run = run(1);
        var action = visit(run, Mode.LOAD_ONLY);
        for (int i = 0; i < 20 && bag.getItemStack() == null; i++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(44, bag.getItemStack().stackSize);
        switch (change) {
            case "window" -> {
                player.openContainer = null;
                assertThrows(ClickReceipts.Hold.class, () -> {
                    for (int i = 0; i < 16; i++) action.tick(mc);
                });
                verify(mc.playerController, times(1)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
                return;
            }
            case "full" -> {
                for (int i = 9; i < 36; i++) bag.mainInventory[i] = new ItemStack(new Item(), 64);
                assertThrows(ClickReceipts.Hold.class, () -> {
                    for (int i = 0; i < 6; i++) action.tick(mc);
                });
                assertEquals(44, bag.getItemStack().stackSize);
                return;
            }
            case "repeated" -> {
                for (int i = 0; i < 80; i++) {
                    if (bag.getItemStack() != null) correct(1, 0);
                    if (action.tick(mc) != RUNNING) break;
                    if (bag.getItemStack() == null) correct(0, 0);
                }
                assertFalse(action.hasPendingTransfer());
                assertNull(bag.getItemStack());
                verify(mc.playerController, times(8)).windowClick(eq(5), anyInt(), anyInt(), anyInt(), same(player));
                return;
            }
            case "cursor" -> {
                bag.getItemStack().stackSize--;
                bag.mainInventory[11] = new ItemStack(ingots.getItem(), 1);
            }
            case "source" -> bag.mainInventory[10] = new ItemStack(new Item());
            default -> correct(1, 0);
        }
        for (int i = 0; i < 8 && bag.getItemStack() != null; i++) assertEquals(RUNNING, action.tick(mc));
        assertNull(bag.getItemStack());
        assertEquals(44, run.remainingItemsToLoad.get(key));
        if (change.equals("pipe")) correct(0, 0);
        assertEquals(DONE, finish(action), action.getFailureReason());
        assertEquals(44, machine.getStackInSlot(0).stackSize);
        assertEquals(0, run.remainingItemsToLoad.get(key));
        assertNull(bag.getItemStack());
    }

    @ParameterizedTest @ValueSource(strings = {"ok", "consumed", "source", "cursor", "item", "tag"})
    void leftClickTopOffChecksBothSlotsAndReturnsOnlyTheSurplus(String change) {
        allowed = true;
        ingots.stackSize = 64;
        var input = window.getSlot(0);
        input.putStack(new ItemStack(ingots.getItem(), 26));
        var clicks = new com.gtnhrts.interaction.click.GuiClickDriver();
        clicks.enqueueMachineInput(window, window.getSlot(12), input, 38);
        assertTrue(clicks.tick(mc));
        assertEquals(64, bag.getItemStack().stackSize);
        assertNull(bag.mainInventory[10]);
        clicks.setCooldown(0);
        switch (change) {
            case "consumed" -> {
                machine.decrStackSize(0, 1);
                assertTrue(clicks.tick(mc));
                assertEquals(25, bag.getItemStack().stackSize);
                assertTrue(clicks.tick(mc));
                assertEquals(25, bag.mainInventory[10].stackSize);
                assertNull(bag.getItemStack());
                return;
            }
            case "source" -> bag.mainInventory[10] = new ItemStack(ingots.getItem(), 1);
            case "cursor" -> bag.getItemStack().stackSize--;
            case "item" -> input.putStack(new ItemStack(new Item(), 26));
            case "tag" -> {
                input.getStack().setTagCompound(new NBTTagCompound());
                input.getStack().getTagCompound().setString("variant", "different");
            }
            default -> {
                assertTrue(clicks.tick(mc));
                assertEquals(64, input.getStack().stackSize);
                assertEquals(26, bag.getItemStack().stackSize);
                clicks.setCooldown(0);
                assertTrue(clicks.tick(mc));
                assertEquals(26, bag.mainInventory[10].stackSize);
                assertNull(bag.getItemStack());
                assertFalse(clicks.hasQueuedOps());
                return;
            }
        }
        clicks.tick(mc);
        assertTrue(clicks.inputDrift());
        assertEquals(1, clicks.dispatchCount());
        assertFalse(clicks.hasQueuedOps());
    }
}
