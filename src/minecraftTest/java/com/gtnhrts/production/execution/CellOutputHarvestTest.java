package com.gtnhrts.production.execution;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.production.execution.actions.ProductionLineAction;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.util.GTRecipe;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;
import net.minecraftforge.fluids.IFluidContainerItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CellOutputHarvestTest {
    private static final ItemKey GAS = ItemKey.fluid("hydrogen");
    private static final ItemKey PRODUCT = ItemKey.of("test:leggings");
    private static final Map<String, String> FRESH = Map.of("gtnhrts.stock-only/" + GAS.canonicalKey(), "make-new");
    private static final BlockPos3 POS = new BlockPos3(16, 64, 3), BOX = POS.up();
    private final WorldStation station = WorldStation.gtMachine(POS, "gt.recipe.electrolyzer", "Electrolyzer", 2, 211, -1);
    private final Minecraft mc = mock(Minecraft.class);
    private final ToIntFunction<ItemKey> held = key -> JobRecoveryManager.countTargetInInventory(mc, key);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final TileEntity tile = machineTile();
    private final InventoryBasic machine = new InventoryBasic("machine", false, 9);
    private final InventoryBasic box = new InventoryBasic("box", false, 27);
    private final List<BlockPos3> visits = new ArrayList<>();
    private final ClickReceipts receipts = ClickReceipts.live();
    private final StorageAccessConfig rules = mock(StorageAccessConfig.class);
    private final MockedStatic<Loader> loader = mockStatic(Loader.class);
    private final MockedStatic<StationRegistry> registry = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
    private final MockedStatic<StorageAccessConfig> access = mockStatic(StorageAccessConfig.class);
    private final MockedStatic<GtMachineInspector> gt = mockStatic(GtMachineInspector.class);
    private final MockedStatic<ItemKeyAdapter> items = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
    private final MockedStatic<HeadlessContainerHelper> windows = mockStatic(HeadlessContainerHelper.class);
    private MockedConstruction<WalkAndOpenAction> walks;
    private boolean export = true;
    private final org.mockito.MockedConstruction<com.gtnhrts.world.RemoteMteGuiProbe.Read> remote =
            mockConstruction(com.gtnhrts.world.RemoteMteGuiProbe.Read.class, (read, context) -> {
                when(read.pending(eq(mc), any())).thenAnswer(call -> {
                    var sync = mock(com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync.class);
                    var open = machineWindow();
                    when(sync.received(open, "itemAutoOutput")).thenReturn(export);
                    java.util.function.BiConsumer<com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync,
                            net.minecraft.inventory.Container> receive = call.getArgument(1);
                    receive.accept(sync, open);
                    return false;
                });
            });
    private short tx;

    private static class Cell extends Item implements IFluidContainerItem {
        int fixedAmount = 1000;
        int capacity = 32000;
        public FluidStack getFluid(ItemStack stack) {
            var fluid = mock(FluidStack.class);
            fluid.amount = stack.hasTagCompound() ? stack.getTagCompound().getInteger("amount") : fixedAmount;
            when(fluid.getFluid()).thenReturn(new Fluid(stack.getItemDamage() == 30003 ? "chlorine" : "hydrogen"));
            return fluid;
        }
        public int getCapacity(ItemStack stack) { return capacity; }
        public int fill(ItemStack stack, FluidStack f, boolean commit) { return 0; }
        public FluidStack drain(ItemStack stack, int n, boolean commit) { return null; }
    }

    private final Item cell = new Cell().setHasSubtypes(true);

    private ItemStack cells(int count, int amount) {
        var stack = new ItemStack(cell, count, 30001);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setInteger("amount", amount);
        return stack;
    }

    private TileEntity machineTile() {
        return mock(TileEntity.class, withSettings().extraInterfaces(IGregTechTileEntity.class)
                .defaultAnswer(call -> call.getMethod().getName().equals("getMetaTileID")
                        ? station.metaTileId : RETURNS_DEFAULTS.answer(call)));
    }

    private void loadMachine(TileEntity host) {
        when(mc.theWorld.getTileEntity(POS.x, POS.y, POS.z)).thenReturn(host);
        gt.when(() -> GtMachineInspector.inspectTileEntity(host, POS)).thenReturn(station);
        gt.when(() -> GtMachineInspector.inspectSlotLayout(host))
                .thenReturn(new GtMachineInspector.SlotLayout(0, 1, 1, 2, -1, -1));
    }

    @BeforeEach void start() {
        items.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("gregtech:gt.metaitem.01");
        var stations = mock(StationRegistry.class);
        registry.when(StationRegistry::get).thenReturn(stations);
        when(stations.collectPlayerInventoryStock(player)).thenCallRealMethod();
        when(stations.getRecoveryStation(POS)).thenReturn(station);
        when(stations.getStationAt(POS)).thenReturn(station);
        access.when(StorageAccessConfig::get).thenReturn(rules);
        when(rules.canOperateDirectly(station)).thenReturn(true);
        when(rules.isStorageReadable(eq(BOX), any(), any())).thenReturn(true);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = player;
        player.inventory = bag;
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        loadMachine(tile);
        gt.when(() -> GtMachineInspector.candidateOutputBoxes(mc.theWorld, POS)).thenReturn(List.of(BOX));
        gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, POS, true)).thenReturn(List.of(BOX));
        windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenAnswer(c -> player.openContainer);
        windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(c -> player.openContainer = null);
        walks = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
            var pos = (BlockPos3) context.arguments().get(0);
            when(walk.tick(mc)).thenAnswer(c -> {
                visits.add(pos);
                player.openContainer = pos.equals(POS) ? machineWindow() : new ContainerChest(bag, box);
                player.openContainer.windowId = visits.size();
                ChestWindowSync.applied(player.openContainer, visits.size(), player.openContainer.inventorySlots.size());
                return DONE;
            });
        });
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int id = call.getArgument(0), slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            assertEquals(player.openContainer.windowId, id);
            var result = player.openContainer.slotClick(slot, button, mode, player);
            receipts.sent(link, id, slot, button, mode, ++tx);
            receipts.confirmed(link, id, tx, true);
            return result;
        });
        receipts.reset();
        ClickReceipts.enterDispatch();
    }

    private ModularContainer machineWindow() {
        var slots = new ContainerChest(bag, machine);
        var gui = mock(ModularContainer.class, RETURNS_DEEP_STUBS);
        gui.inventorySlots = slots.inventorySlots;
        when(gui.getSlot(anyInt())).thenAnswer(c -> slots.getSlot(c.getArgument(0)));
        when(gui.slotClick(anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(c ->
                slots.slotClick(c.getArgument(0), c.getArgument(1), c.getArgument(2), player));
        var data = mock(PosGuiData.class);
        when(data.getTileEntity()).thenAnswer(c -> mc.theWorld.getTileEntity(POS.x, POS.y, POS.z));
        when(gui.getGuiData()).thenReturn(data);
        when(gui.getSyncManager().isOpen()).thenReturn(true);
        var panel = gui.getSyncManager().getMainPSM();
        when(panel.isInitialised()).thenReturn(true);
        doReturn(null).when(panel).findSyncHandlerNullable("powerSwitch", BooleanSyncValue.class);
        var toggle = mock(BooleanSyncValue.class);
        when(toggle.getBoolValue()).thenReturn(export);
        doReturn(toggle).when(panel).findSyncHandlerNullable("itemAutoOutput", BooleanSyncValue.class);
        return gui;
    }

    @AfterEach void finish() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
        walks.close();
        remote.close();
        windows.close();
        items.close();
        gt.close();
        access.close();
        registry.close();
        loader.close();
    }

    private ProductionPlan plan() {
        return plan(1000);
    }

    private ProductionPlan plan(int unit) {
        var feed = ItemKey.of("test:methanol");
        var empty = ItemKey.of("IC2:itemCellEmpty");
        var source = mock(GTRecipe.class);
        source.mOutputs = new ItemStack[]{cells(4, unit)};
        var recipe = new RecipeStep("gt_cellfl:gt.recipe.electrolyzer:208:fluid:hydrogen@0",
                RecipeStep.Kind.GT_MACHINE, station.machineId, 2, -1, 20,
                List.of(IngredientSpec.consumed(feed, 1), IngredientSpec.consumed(empty, 4)),
                List.of(), false, GAS, 4 * unit, List.of()).withProductsOf(source);
        var plan = ProductionPlanner.plan(GAS, 8 * unit, Map.of(feed, 2, empty, 8), List.of(station),
                key -> GAS.equals(key) ? List.of(recipe) : List.of());
        assertTrue(plan.success, plan::availabilitySummary);
        assertEquals(1, plan.stages.size());
        assertTrue(plan.stages.get(0).recipe.primaryFluidInCells());
        return plan;
    }

    private boolean tick(IExecutionStep action) {
        var status = action.tick(mc);
        assertNotEquals(FAILED, status, action::getFailureReason);
        if (receipts.unsettled()) {
            var open = player.openContainer;
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), open, open.windowId));
            receipts.reset();
        }
        return status == RUNNING;
    }

    private ActiveMachineRun sample(ProductionPlan plan) {
        var run = new ActiveMachineRun(plan.stages.get(0), 0);
        sample(run);
        return run;
    }

    private void sample(ActiveMachineRun run) {
        var load = new MachineProcessAction(run, MachineProcessAction.Mode.FULL, false, Map.of());
        for (int t = 0; t < 100 && !run.outputBoxesChecked; t++) tick(load);
        assertTrue(run.outputBoxesChecked);
        assertEquals(0, tx);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
    }

    private void finishVisit(IExecutionStep action) {
        for (int t = 0; t < 120; t++) if (!tick(action)) {
            assertNull(bag.getItemStack());
            return;
        }
        fail(action.getStatusText());
    }

    private MachineProcessAction collect(ActiveMachineRun run) {
        return new MachineProcessAction(run, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, Map.of());
    }

    @Test void aRemoteCellCountAvoidsOpeningTheBoxBeforeLoading() {
        try (var observations = mockStatic(WorkshopObservations.class)) {
            var remoteStock = mock(WorkshopObservations.class);
            observations.when(WorkshopObservations::get).thenReturn(remoteStock);
            when(remoteStock.cellCount(eq(BOX), anyLong())).thenReturn(2);
            var run = sample(plan());
            assertEquals(List.of(POS), visits);
            assertEquals(2, run.outputBoxes.get(BOX).initialCount());
            verify(remoteStock).watchCells(eq(BOX), any(ItemStack.class), anyLong());
        }
    }

    @Test void collectsOnlyNewCellsFromTheEnabledOutputBox() {
        bag.setInventorySlotContents(9, cells(5, 1000));
        box.setInventorySlotContents(0, cells(1, 32000));
        box.setInventorySlotContents(1, cells(2, 1000));
        var run = sample(plan());
        assertEquals(List.of(BOX, POS), visits);
        assertTrue(walks.constructed().stream().flatMap(w -> mockingDetails(w).getInvocations().stream())
                .anyMatch(i -> i.getMethod().getName().equals("requireReachableStand")));
        assertEquals(2, run.outputBoxes.get(BOX).initialCount());
        machine.setInventorySlotContents(1, cells(3, 1000));
        box.setInventorySlotContents(1, cells(7, 1000));
        finishVisit(collect(run));
        assertEquals(8000, run.collectedOutput, visits::toString);
        assertEquals(List.of(BOX, POS, POS, BOX), visits);
        assertEquals(13, bag.mainInventory[9].stackSize);
        assertEquals(2, box.getStackInSlot(1).stackSize);
        assertEquals(32000, cellAmount(box.getStackInSlot(0)));
        assertNull(bag.getItemStack());
    }

    private static int cellAmount(ItemStack stack) { return ItemKeyAdapter.getContainedFluid(stack).amount; }

    @Test void chlorineUsesTheIndexedOutputAndLeavesOldByproductsAfterTwoTrips() {
        var carbon = new ItemStack(new Item().setHasSubtypes(true), 1, 55);
        var chlorine = cells(3, 1000);
        chlorine.setItemDamage(30003);
        var source = mock(GTRecipe.class);
        source.mOutputs = new ItemStack[]{carbon, chlorine};
        var key = ItemKeyAdapter.fromStack(carbon);
        var feed = ItemKey.of("test:chloroform");
        var recipe = new RecipeStep("gt_cellfl:gt.recipe.electrolyzer:59:fluid:chlorine@0",
                RecipeStep.Kind.GT_MACHINE, station.machineId, 2, -1, 0, false, false, 10000, 0, 1,
                20, List.of(IngredientSpec.consumed(feed, 1)), List.of(), false, ItemKey.fluid("chlorine"),
                3000, List.of(new RecipeStep.ItemAmount(key, 1))).withProductsOf(source);
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 5, 15000, Map.of(feed, 5), List.of());
        var run = new ActiveMachineRun(stage, 0);
        box.setInventorySlotContents(0, carbon.copy());
        box.setInventorySlotContents(1, chlorine.copy());
        sample(run);
        for (int wave : new int[]{4, 1}) {
            box.getStackInSlot(0).stackSize += wave;
            box.getStackInSlot(1).stackSize += wave * 3;
            finishVisit(collect(run));
            assertEquals(wave == 4 ? 12000 : 15000, run.collectedOutput);
            assertEquals(1, box.getStackInSlot(0).stackSize);
            assertEquals(3, box.getStackInSlot(1).stackSize);
            java.util.Arrays.fill(bag.mainInventory, null);
        }
        assertEquals(Map.of(key, 5), run.receivedByproducts);
        assertTrue(run.isComplete());
    }

    @Test void exactCellDeltaSurvivesOffloadAndChangingTankStock() {
        box.setInventorySlotContents(0, cells(1, 32000));
        box.setInventorySlotContents(3, cells(4, 750));
        var run = sample(plan(750));
        box.setInventorySlotContents(0, cells(2, 16000));
        var other = cells(2, 750);
        other.setItemDamage(30002);
        box.setInventorySlotContents(1, other);
        box.setInventorySlotContents(2, new ItemStack(new Item(), 8));
        box.setInventorySlotContents(3, cells(9, 750));
        finishVisit(collect(run));
        assertEquals(3750, run.collectedOutput);
        assertEquals(4, box.getStackInSlot(3).stackSize);
        assertEquals(5, bag.mainInventory[9].stackSize);
        bag.setInventorySlotContents(9, null);
        box.setInventorySlotContents(3, cells(10, 750));
        finishVisit(collect(run));
        assertEquals(6000, run.collectedOutput);
        assertEquals(3, bag.mainInventory[9].stackSize);
        assertEquals(7, box.getStackInSlot(3).stackSize);
        assertEquals(8, box.getStackInSlot(2).stackSize);
        assertEquals(2, box.getStackInSlot(1).stackSize);
        assertEquals(2, box.getStackInSlot(0).stackSize);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void refillAndWindowLossCreditOnlyTheAcceptedStack(boolean closeBeforePoll) {
        var run = sample(plan());
        box.setInventorySlotContents(1, cells(8, 1000));
        var action = collect(run);
        for (int t = 0; t < 50 && bag.mainInventory[9] == null; t++) {
            assertEquals(RUNNING, action.tick(mc));
            if (!receipts.unsettled()) continue;
            var open = player.openContainer;
            if (bag.mainInventory[9] != null && closeBeforePoll) {
                player.openContainer = null;
                assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(mc.getNetHandler(), null, -1));
                assertTrue(receipts.allAcceptedOnSameConnection(mc.getNetHandler()));
                bag.mainInventory[9].stackSize--;
                assertFalse(action.tryAcceptBeforeWindowLoss(mc));
                bag.mainInventory[9].stackSize++;
                assertTrue(action.tryAcceptBeforeWindowLoss(mc));
                assertFalse(action.tryAcceptBeforeWindowLoss(mc));
            } else {
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), open, open.windowId));
            }
            receipts.reset();
            if (box.getStackInSlot(1) == null) box.setInventorySlotContents(1, cells(8, 1000));
        }
        assertEquals(8, bag.mainInventory[9].stackSize);
        player.openContainer = null;
        finishVisit(action);
        assertEquals(8000, run.collectedOutput);
        assertEquals(8, box.getStackInSlot(1).stackSize);
        assertEquals(2, tx);
    }

    @ParameterizedTest @ValueSource(strings = {"disabled", "permission", "paired", "busy", "blocked", "noBox"})
    void optionalBoxNeverBlocksDirectCollection(String scenario) {
        var run = new ActiveMachineRun(plan().stages.get(0), 0);
        if (scenario.equals("disabled")) export = false;
        if (scenario.equals("permission")) {
            var item = ItemKeyAdapter.fromStack(cells(1, 1000));
            when(rules.isStorageReadable(eq(BOX), any(), eq(item))).thenReturn(false);
        }
        if (scenario.equals("paired"))
            registry.when(() -> StationRegistry.findPairedDoubleChestPos(mc.theWorld, BOX)).thenReturn(BOX.up());
        if (scenario.equals("blocked")) {
            when(mc.theWorld.getBlock(BOX.x, BOX.y, BOX.z)).thenReturn(net.minecraft.init.Blocks.chest);
            when(mc.theWorld.isSideSolid(BOX.x, BOX.y + 1, BOX.z, net.minecraftforge.common.util.ForgeDirection.DOWN))
                    .thenReturn(true);
        }
        if (scenario.equals("busy")) run.otherRunPorts.add(BOX);
        if (scenario.equals("noBox")) {
            gt.when(() -> GtMachineInspector.candidateOutputBoxes(mc.theWorld, POS)).thenReturn(List.of());
            gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, POS, true)).thenReturn(List.of());
        }
        sample(run);
        assertTrue(run.outputBoxes.isEmpty());
        machine.setInventorySlotContents(1, cells(8, 1000));
        finishVisit(collect(run));
        assertFalse(visits.contains(BOX));
        assertEquals(8000, run.collectedOutput);
    }

    @Test void inputProxySamplesBeforeOpeningItsSupplyPort() {
        var run = new ActiveMachineRun(plan().stages.get(0), 0);
        var input = ProductionLine.PortBinding.generic(BOX.up(), ProductionLine.PortRole.INPUT_PORT);
        run.boundLine = ProductionLine.singleMachineProxy("a", "Electrolyzer", POS, List.of(input), List.of(), null);
        when(rules.isLinePermitted(run.boundLine)).thenReturn(true);
        when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
        when(rules.isLinePortPermitted(run.boundLine, BOX.up())).thenReturn(true);
        box.setInventorySlotContents(1, cells(3, 1000));
        var load = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.LOAD_ONLY);
        for (int t = 0; t < 30 && !run.outputBoxesChecked; t++) tick(load);
        assertEquals(List.of(BOX), visits);
        assertEquals(3, run.outputBoxes.get(BOX).initialCount());
        assertEquals(0, tx);
    }

    private ProductionJob runningJob(ProductionPlan plan, ActiveMachineRun run) {
        var job = spy(new ProductionJob(plan));
        doReturn(List.of(run)).when(job).getRunningRunsSnapshot();
        return job;
    }

    private JobRecoveryManager.RecoverySnapshot checkpoint(ProductionPlan plan, ActiveMachineRun run, boolean shared) {
        var order = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, GAS, 8000, true, Map.of()).bind("hydrogen");
        return (shared ? order.sharingInventory() : order).checkpointJob(mc, true, runningJob(plan, run));
    }

    private JobRecoveryManager recovery(Path dir) throws Exception {
        var data = Minecraft.class.getDeclaredField("mcDataDir");
        data.setAccessible(true);
        data.set(mc, dir.toFile());
        var constructor = JobRecoveryManager.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void resumeRespectsHydrogenStockRuleForItemOrder(boolean shared, boolean useStock, @TempDir Path dir) throws Exception {
        ((Cell) cell).capacity = 1000;
        var pins = useStock ? Map.<String, String>of() : FRESH;
        var reactor = WorldStation.gtMachine(BOX.up(), "gt.recipe.chemicalreactor", "Reactor", 2, 212, -1);
        var stations = List.of(station, reactor);
        var gas = plan().stages.get(0);
        var finish = new RecipeStep("gt:finish", RecipeStep.Kind.GT_MACHINE, reactor.machineId, 2, -1, 20,
                List.of(IngredientSpec.consumed(GAS, 8000)), List.of(), false, PRODUCT, 1, List.of());
        IRecipeSource recipes = key -> key.equals(PRODUCT) ? List.of(finish)
                : key.equals(GAS) ? List.of(gas.recipe) : List.of();
        bag.setInventorySlotContents(9, cells(2, 1000));
        var stock = StationRegistry.get().collectPlayerInventoryStock(player);
        assertEquals(2000, stock.get(GAS));
        stock.putAll(gas.consumedInputs);
        var plan = ProductionPlanner.plan(PRODUCT, 1, true, stock, stations, recipes, pins);
        assertTrue(plan.success, plan::availabilitySummary);
        assertEquals(2, plan.stages.size());
        var order = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, PRODUCT, 1, true, pins).bind("leggings");
        if (shared) order = order.sharingInventory();
        export = false;
        var run = sample(plan);
        assertEquals(8000, run.stage.expectedOutputCount);
        machine.setInventorySlotContents(1, cells(3, 1000));
        finishVisit(collect(run));
        assertEquals(3000, run.collectedOutput);
        var job = runningJob(plan, run);
        var snap = order.checkpointJob(mc, true, job);
        if (shared) {
            try (var files = mockStatic(StorageCacheStore.class)) {
                files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("electrolysis");
                var manager = recovery(dir);
                manager.saveSnapshotDirect(mc, snap);
                manager.saveBeforeWorldChange(order.checkpointJob(null, true, job));
                manager.clearMemoryCache();
                snap = manager.loadForOrder(mc, "leggings");
            }
        }
        assertEquals(useStock ? Map.of() : Map.of(GAS, 3000), snap.intermediates.available(held));
        machine.setInventorySlotContents(1, cells(5, 1000));
        var action = new MachineRecoveryHarvestAction(snap);
        finishVisit(action);
        assertEquals(5, action.getItemsExtracted());
        int received = action.takeReceivedTarget();
        var recovered = action.takeRecoveredOutputs();
        assertEquals(useStock ? Map.of(ItemKeyAdapter.fromStack(cells(1, 1000)), 5) : Map.of(GAS, 5000), recovered);
        var resumed = snap.withIntermediates(snap.intermediates.received(recovered, held)).receivedTarget(received)
                .afterHarvest(held.applyAsInt(PRODUCT)).checkpoint(true, List.of(), 42);
        assertEquals(0, resumed.confirmedOutput);
        var available = resumed.intermediates.available(held);
        var now = StationRegistry.get().collectPlayerInventoryStock(player);
        assertEquals(10000, now.get(GAS));
        now.putAll(gas.consumedInputs);
        var next = ProductionPlanner.planWithPreview(PRODUCT, resumed.computeRemaining(held.applyAsInt(PRODUCT)),
                true, now, stations, recipes, resumed.recipePins, null, POS, null, () -> false, available);
        assertTrue(next.success, next::availabilitySummary);
        assertEquals(useStock ? Map.of() : Map.of(GAS, 8000), available);
        assertEquals(List.of(finish.recipeId), next.stages.stream().map(s -> s.recipe.recipeId).toList());

        // 用掉或卸下本单的氢后再次存档，随后补入同名旧货也不能恢复这笔余额。
        bag.setInventorySlotContents(9, cells(2, 1000));
        var spent = resumed.checkpointJob(mc, true, new ProductionJob(next));
        bag.setInventorySlotContents(9, cells(10, 1000));
        assertTrue(spent.intermediates.available(held).isEmpty());
    }

    private JobRecoveryManager.RecoverySnapshot intermediate(ActiveMachineRun run) {
        var plan = ProductionPlan.ok(PRODUCT, 1, List.of(run.stage), Map.of(), Map.of(), null);
        var order = JobRecoveryManager.RecoverySnapshot.beginOrder(mc, PRODUCT, 1, true, FRESH);
        run.loadedOnce = true;
        return order.checkpointJob(mc, true, runningJob(plan, run));
    }

    @Test void intermediateKeepsOnlyTheFedBalanceAcrossRestarts(@TempDir Path dir) {
        ((Cell) cell).capacity = 1000;
        var run = new ActiveMachineRun(plan(750).stages.get(0), 0);
        run.remainingItemsToLoad.replaceAll((key, count) -> count / 2);
        var snap = intermediate(run);
        var file = dir.resolve("partial.properties").toFile();
        // 只投足一批四只，分两次收。第二次多出的两只和下一次的旧货都不能再入账。
        record Pickup(int cells, int credit, int balance) {}
        for (var step : List.of(new Pickup(1, 750, 750), new Pickup(5, 2250, 3000), new Pickup(2, 0, 3000))) {
            JobRecoveryManager.writeSnapshot(file, snap);
            snap = JobRecoveryManager.readSnapshot(file);
            machine.setInventorySlotContents(1, cells(step.cells(), 750));
            var action = new MachineRecoveryHarvestAction(snap);
            finishVisit(action);
            assertEquals(step.cells(), action.getItemsExtracted());
            assertEquals(0, action.takeReceivedTarget());
            var outputs = action.takeRecoveredOutputs();
            assertEquals(step.credit(), outputs.getOrDefault(GAS, 0));
            snap = snap.withIntermediates(snap.intermediates.received(outputs, held));
            assertEquals(Map.of(GAS, step.balance()), snap.intermediates.available(held));
        }
        assertEquals(6000, held.applyAsInt(GAS));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void tankAndReturnedOrByproductCellsCannotReplaceThePrimaryCells(boolean primaryCells) {
        ((Cell) cell).capacity = 1000;
        var stage = plan().stages.get(0);
        if (!primaryCells) {
            var tankRecipe = new RecipeStep("gt:tank", RecipeStep.Kind.GT_MACHINE, station.machineId, 2, -1, 20,
                    stage.recipe.inputs, List.of(), false, GAS, 4000,
                    List.of(new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(cells(1, 1000)), 1)));
            stage = new ProductionPlan.PlannedStage(0, tankRecipe, station, 2, 8000, stage.consumedInputs, List.of());
        }
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.clear();
        var action = new MachineRecoveryHarvestAction(intermediate(run));
        machine.setInventorySlotContents(0, cells(1, 1000));
        machine.setInventorySlotContents(1, cells(1, primaryCells ? 750 : 1000));
        var gas = ItemKeyAdapter.getContainedFluid(cells(1, 1000));
        when(gas.copy()).thenReturn(gas);
        when(gas.isFluidEqual(gas)).thenReturn(true);
        var tank = new FluidSlotSyncHandler(new FluidTank(8000)).canDrainSlot(true).canFillSlot(false);
        tank.setValue(gas, false, false);
        var carrier = new Cell() {
            public int getCapacity(ItemStack s) { return 1000; }
            public FluidStack getFluid(ItemStack s) { return s.hasTagCompound() ? gas : null; }
            public int fill(ItemStack s, FluidStack f, boolean commit) {
                if (commit) s.setTagCompound(cells(1, 1000).getTagCompound());
                return 1000;
            }
        };
        bag.setInventorySlotContents(9, new ItemStack(carrier));
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(any())).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(eq(tank), anyBoolean())).thenAnswer(call -> {
                carrier.fill(bag.getItemStack(), gas, true);
                tank.setValue(null, false, false);
                return true;
            });
            finishVisit(action);
        }
        assertEquals(2, action.getItemsExtracted());
        assertEquals(0, action.takeReceivedTarget());
        assertEquals(primaryCells ? 2750 : 3000, held.applyAsInt(GAS));
        assertEquals(primaryCells ? 0 : 1000, action.takeRecoveredOutputs().getOrDefault(GAS, 0));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void sharedOrderKeepsCellReceiptsAcrossRestarts(boolean split, @TempDir Path dir) throws Exception {
        try (var files = mockStatic(StorageCacheStore.class)) {
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("electrolysis");
            var manager = recovery(dir);
            var plan = plan();
            var run = new ActiveMachineRun(plan.stages.get(0), 0);
            run.loadedOnce = true;
            run.remainingItemsToLoad.clear();
            run.collectedOutput = 3000;
            bag.setInventorySlotContents(9, cells(6, 1000));
            var snap = checkpoint(plan, run, true);
            int confirmed = 3000;
            for (int count : split ? new int[]{2, 3} : new int[]{5}) {
                manager.saveParked(mc, snap);
                manager.saveSnapshotDirect(mc, snap);
                if (split) manager.saveSnapshotDirect(mc, snap.bind("other"));
                manager.clearMemoryCache();
                mc.theWorld = mock(WorldClient.class);
                var host = machineTile();
                loadMachine(host);
                if (split) assertFalse(manager.loadForOrder(mc, "other").expectsCells(POS, host));
                snap = manager.loadForOrder(mc, "hydrogen").forEntry(8000, Map.of()).withFluidBalances(List.of());
                assertEquals(confirmed, snap.confirmedOutput);
                assertEquals(8000 - confirmed, snap.computeRemaining(32000));
                machine.setInventorySlotContents(1, cells(count, 1000));
                var action = new MachineRecoveryHarvestAction(snap);
                finishVisit(action);
                assertEquals(count, action.getItemsExtracted());
                snap = snap.receivedTarget(action.takeReceivedTarget());
                confirmed += count * 1000;
                assertEquals(confirmed, snap.confirmedOutput);
                java.util.Arrays.fill(bag.mainInventory, null);
            }
            manager.saveParked(mc, snap);
            manager.saveSnapshotDirect(mc, snap);
            manager.clearMemoryCache();
            snap = manager.loadForOrder(mc, "hydrogen");
            assertEquals(8000, snap.confirmedOutput);
            assertEquals(0, snap.afterHarvest(0).computeRemaining(0));
            machine.setInventorySlotContents(1, cells(5, 1000));
            var later = new MachineRecoveryHarvestAction(snap);
            finishVisit(later);
            assertEquals(5, later.getItemsExtracted());
            assertEquals(0, later.takeReceivedTarget());
            manager.saveSnapshotDirect(mc, snap.afterHarvest(0).checkpoint(true, List.of(), System.currentTimeMillis()));
            manager.clearMemoryCache();
            assertEquals(0, manager.loadForOrder(mc, "hydrogen").computeRemaining(0));
        }
    }

    @Test void unloadingUsesOnlyTheInterruptedOrdersAssignedMachine(@TempDir Path dir) throws Exception {
        try (var files = mockStatic(StorageCacheStore.class)) {
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("first");
            var manager = recovery(dir);
            var plan = plan();
            var run = new ActiveMachineRun(plan.stages.get(0), 0);
            run.loadedOnce = true;
            run.remainingItemsToLoad.clear();
            var snap = checkpoint(plan, run, true);
            manager.saveSnapshotDirect(mc, snap);
            run.collectedOutput = 3000;
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("second");
            manager.saveBeforeWorldChange(snap.checkpointJob(null, true, runningJob(plan, run)));
            manager.clearMemoryCache();
            assertNull(manager.load(mc));
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("first");
            var saved = manager.load(mc);
            assertEquals(3000, saved.confirmedOutput);
            machine.setInventorySlotContents(1, cells(8, 1000));
            var action = new MachineRecoveryHarvestAction(saved);
            finishVisit(action);
            assertEquals(5000, action.takeReceivedTarget());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cacheTracksFedAndCollectedCellsEvenWhenConfirmedTotalIsUnchanged(boolean parked, @TempDir Path dir)
            throws Exception {
        try (var files = mockStatic(StorageCacheStore.class)) {
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("first");
            var manager = recovery(dir);
            var plan = plan();
            var run = new ActiveMachineRun(plan.stages.get(0), 0);
            run.loadedOnce = true;
            run.remainingItemsToLoad.replaceAll((key, count) -> count / 2);
            java.util.function.Consumer<JobRecoveryManager.RecoverySnapshot> save = snap -> {
                if (parked) manager.saveParked(mc, snap);
                else manager.saveSnapshotDirect(mc, snap);
            };
            save.accept(checkpoint(plan, run, true));
            run.remainingItemsToLoad.clear();
            var fullyFed = checkpoint(plan, run, true);
            save.accept(fullyFed);
            save.accept(fullyFed);
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("second");
            assertNull(manager.loadForOrder(mc, "hydrogen"));
            files.when(() -> StorageCacheStore.resolveCurrentWorldKey(mc)).thenReturn("first");
            var snap = manager.loadForOrder(mc, "hydrogen");
            assertNull(manager.loadForOrder(mc, "other"));
            assertTrue(snap.expectsCells(POS, tile));
            snap = snap.withPreviousOutput(1000);
            assertEquals(2000, snap.receiveCells(POS, tile, cells(2, 1000), 2000));
            save.accept(snap);
            manager.clearMemoryCache();
            snap = manager.loadForOrder(mc, "hydrogen");
            machine.setInventorySlotContents(1, cells(8, 1000));
            var action = new MachineRecoveryHarvestAction(snap);
            finishVisit(action);
            assertEquals(6000, action.takeReceivedTarget());
            assertTrue(snap.expectsCells(POS, tile));
            assertFalse(snap.expectsCells(POS, machineTile()));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoveredCellsAreCreditedOnceAfterOffloadOrWindowLoss(boolean close) {
        var plan = plan();
        var run = new ActiveMachineRun(plan.stages.get(0), 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.collectedOutput = 3000;
        bag.setInventorySlotContents(9, cells(6, 1000));
        var snapshot = checkpoint(plan, run, true);
        assertEquals(5000, snapshot.computeRemaining(32000));
        assertEquals(List.of(POS), snapshot.inFlightMachines);
        machine.setInventorySlotContents(1, cells(5, 1000));
        var action = new MachineRecoveryHarvestAction(snapshot);
        for (int t = 0; t < 25 && tx == 0; t++) tick(action);
        assertEquals(1, tx);
        if (close) player.openContainer = null;
        finishVisit(action);
        assertEquals(5, action.getItemsExtracted());
        assertEquals(Map.of(ItemKeyAdapter.fromStack(cells(1, 1000)), 5), action.takeRecoveredOutputs());
        var resumed = snapshot.receivedTarget(action.takeReceivedTarget());
        assertEquals(0, resumed.computeRemaining(0));
        assertEquals(8000, resumed.confirmedOutput);
        assertEquals(0, action.takeReceivedTarget());
        assertTrue(action.takeRecoveredOutputs().isEmpty());
        assertEquals(1, tx);
    }

    @ParameterizedTest @ValueSource(strings = {"input", "wrongCell", "tank", "byproduct", "replaced", "unfed",
            "diskInput", "legacy", "invalid", "unregistered", "amount", "fixedAmount", "otherTag", "itemMeta",
            "itemType", "machineMeta", "machineType"})
    void recoveryNeedsAnAttributedPrimaryCell(String scenario, @TempDir Path dir) throws Exception {
        var plan = plan();
        var stage = plan.stages.get(0);
        if (scenario.equals("tank") || scenario.equals("byproduct")) {
            var target = scenario.equals("tank") ? GAS : ItemKey.of("test:carbon");
            var recipe = new RecipeStep("gt:electrolysis", RecipeStep.Kind.GT_MACHINE, station.machineId, 2, -1, 20,
                    stage.recipe.inputs, List.of(), false, target, 4000,
                    List.of(new RecipeStep.ItemAmount(ItemKeyAdapter.fromStack(cells(1, 1000)), 1)));
            stage = new ProductionPlan.PlannedStage(0, recipe, station, 2, 8000, stage.consumedInputs, List.of());
        }
        var run = new ActiveMachineRun(stage, 0);
        if (scenario.equals("tank")) {
            sample(run);
            assertTrue(run.outputBoxes.isEmpty());
            assertEquals(List.of(POS), visits);
        }
        run.loadedOnce = true;
        if (!scenario.equals("unfed")) run.remainingItemsToLoad.clear();
        if (scenario.equals("fixedAmount")) ItemKeyAdapter.primaryCell(stage.recipe).setTagCompound(null);
        if (scenario.equals("unregistered")) items.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("item:1");
        var snap = checkpoint(plan, run, true);
        if (!List.of("input", "wrongCell", "tank", "byproduct", "replaced", "unfed").contains(scenario)) {
            var file = dir.resolve("paused.properties");
            JobRecoveryManager.writeSnapshot(file.toFile(), snap);
            if (scenario.equals("legacy") || scenario.equals("invalid")) {
                var lines = Files.readAllLines(file);
                assertTrue(lines.removeIf(line -> line.startsWith("cellOutput.")));
                if (scenario.equals("invalid")) lines.add("cellOutput.16,64,3=bad,211,gt.recipe.electrolyzer,30001,1000,-,cell");
                Files.write(file, lines);
            }
            snap = JobRecoveryManager.readSnapshot(file.toFile());
            assertNotNull(snap);
            assertEquals("hydrogen", snap.entryId);
            assertEquals(List.of(POS), snap.inFlightMachines);
        }
        if (scenario.startsWith("machine")) {
            var other = WorldStation.gtMachine(POS, scenario.equals("machineType") ? "gt.recipe.mixer" : station.machineId,
                    station.displayName, station.tier, scenario.equals("machineMeta") ? 212 : station.metaTileId, -1);
            gt.when(() -> GtMachineInspector.inspectTileEntity(tile, POS)).thenReturn(other);
        }
        if (scenario.equals("replaced")) loadMachine(machineTile());
        var stack = cells(1, scenario.equals("wrongCell") || scenario.equals("amount") ? 32000 : 1000);
        if (scenario.equals("fixedAmount")) {
            stack.setTagCompound(null);
            ((Cell) cell).fixedAmount = 750;
        }
        if (scenario.equals("otherTag")) stack.getTagCompound().setInteger("variant", 1);
        if (scenario.equals("itemMeta")) stack.setItemDamage(30002);
        if (scenario.equals("itemType")) items.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("test:other");
        machine.setInventorySlotContents(scenario.equals("input") || scenario.equals("diskInput") ? 0 : 1, stack);
        var action = new MachineRecoveryHarvestAction(snap);
        finishVisit(action);
        assertEquals(1, action.getItemsExtracted());
        assertEquals(0, action.takeReceivedTarget());
        assertEquals(8000, snap.computeRemaining(32000));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoveryCapsAtFedBatchesAndDoesNotAddBagGainTwice(boolean fixedOnDisk, @TempDir Path dir) {
        var plan = plan();
        var run = new ActiveMachineRun(plan.stages.get(0), 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.replaceAll((key, total) -> total / 2);
        run.collectedOutput = 1000;
        var product = cells(2, 1000);
        if (fixedOnDisk) {
            ItemKeyAdapter.primaryCell(run.stage.recipe).setTagCompound(null);
            product.setTagCompound(null);
        }
        var snap = checkpoint(plan, run, false);
        if (fixedOnDisk) {
            var file = dir.resolve("fixed.properties").toFile();
            JobRecoveryManager.writeSnapshot(file, snap);
            snap = JobRecoveryManager.readSnapshot(file);
        }
        machine.setInventorySlotContents(1, product);
        machine.setInventorySlotContents(2, product.copy());
        var action = new MachineRecoveryHarvestAction(snap);
        finishVisit(action);
        assertEquals(4, action.getItemsExtracted());
        assertEquals(3000, action.takeReceivedTarget());
        var resumed = snap.receivedTarget(3000);
        assertEquals(4000, resumed.computeRemaining(4000));
        assertEquals(4000, resumed.computeRemaining(0));
    }
}
