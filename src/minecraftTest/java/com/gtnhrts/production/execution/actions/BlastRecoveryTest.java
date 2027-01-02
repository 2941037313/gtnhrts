package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.JobRecoveryManager;
import com.gtnhrts.production.execution.JobRecoveryManager.BlastOutput;
import com.gtnhrts.production.execution.JobRecoveryManager.FluidBalance;
import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.production.execution.MultiblockBatch;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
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
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlastRecoveryTest {
    private static final BlockPos3 OUT = new BlockPos3(3540, 102, 667);
    private static final BlockPos3 FEED = OUT.offset(2, 0, 0);
    private static final BlockPos3 OTHER_FEED = OUT.offset(-2, 0, 0);
    private static final BlockPos3 DRAIN = FEED.offset(0, 3, 0);

    @Test void titaniumSharedBusUsesOneOfTwoEightBucketCellsWithoutNeedingAnEmptyCell() throws Exception {
        var fluid = new Fluid("titaniumtetrachloride");
        var key = ItemKey.fluid(fluid.getName());
        var magnesium = ItemKey.of("test:magnesium");
        var recipe = new RecipeStep("hot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace", 3, 12,
                800, List.of(IngredientSpec.consumed(magnesium, 2), IngredientSpec.circuit(12),
                IngredientSpec.consumed(key, 1000)), null, false, ItemKey.of("test:hot_titanium"), 1, List.of());
        var stage = new PlannedStage(0, recipe, a, 8, 8, Map.of(magnesium, 16, key, 8000), List.of());
        var group = MultiblockBatch.class.getDeclaredConstructor(PlannedStage.class, List.class);
        group.setAccessible(true);
        var run = new ActiveMachineRun(stage, 0);
        var machines = List.of(a, b, c, d).stream().map(m -> WorldStation.gtMultiblock(m.pos,
                recipe.machineId, "EBF", 3, 1000, 2801, false, List.of(), a.inputBuses, m.outputBuses,
                m.inputHatches, List.of())).toList();
        run.parallel = group.newInstance(stage, machines);
        run.sharedFluidDemandMb.put(key.getFluidName(), 88000);
        var player = new InventoryPlayer(null);
        var open = new ContainerChest(player, new InventoryBasic("hatch", false, 9));
        var carrier = new GasCell() {
            @Override public int getCapacity(ItemStack s) { return 8000; }
            @Override public FluidStack getFluid(ItemStack s) {
                return s.hasTagCompound() ? fluid(fluid, s.getTagCompound().getInteger("amount")) : null;
            }
        };
        var cells = new ItemStack(carrier, 2, 32405);
        carrier.fill(cells, fluid(fluid, 8000), true);
        player.setInventorySlotContents(10, cells);
        var slots = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(open, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(32000)).canDrainSlot(false).canFillSlot(true);
        assertTrue(run.parallel.canShareFeed(key));
        assertEquals(4000, run.parallel.limit(FEED, key, 8000));
        try (var items = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            items.when(() -> ItemKeyAdapter.getCachedRegistryId(carrier)).thenReturn("gregtech:gt.metaitem.01");
            var chosen = MultiblockProcessAction.selectHatchCell(run, slots, key, 4000, Map.of(), tank, false);
            assertNotNull(chosen);
            assertSame(cells, chosen.slot.getStack());
            assertEquals(1, chosen.maxPourableCount);
        }
        assertEquals(8000, run.confirmFluidInput(FEED, key, 8000, null));
        assertFalse(run.hasFluidReturns());
        assertEquals(0, run.remainingFluidsToLoad.get(key));
    }

    @Test void sameQuantumTankCanFillBothHatchesWithSixteenDustAndNoSpareTank() throws Exception {
        var powder = ItemKey.of("test:black_steel_dust");
        var o2 = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, a.machineId, 3, -1, 1700, false, false, 1200,
                List.of(IngredientSpec.consumed(powder, 1), IngredientSpec.consumed(o2, 1000)),
                null, false, ItemKey.of("test:black_steel"), 1, List.of());
        var stage = new PlannedStage(0, recipe, a, 16, 16, Map.of(powder, 16, o2, 16000), List.of());
        var group = MultiblockBatch.class.getDeclaredConstructor(PlannedStage.class, List.class);
        group.setAccessible(true);
        var run = new ActiveMachineRun(stage, 0);
        var machines = List.of(a, b, c, d).stream().map(m -> WorldStation.gtMultiblock(m.pos,
                recipe.machineId, "EBF", 3, 1000, 2801, false, List.of(), a.inputBuses, m.outputBuses,
                m.inputHatches, List.of())).toList();
        run.parallel = group.newInstance(stage, machines);
        run.remainingItemsToLoad.put(powder, 0);
        run.sharedFluidDemandMb.put("oxygen", 4000000);
        var player = new InventoryPlayer(null);
        var open = new ContainerChest(player, new InventoryBasic("hatch", false, 9));
        carrier = "quantum";
        var held = new ItemStack(cell, 1, 32407);
        cell.fill(held, fluid(OXYGEN, 3274364), true);
        player.setInventorySlotContents(14, held);
        var slots = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(open, null, null);
        try (var items = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            items.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("gregtech:gt.metaitem.01");
            var fetch = new StorageFetchAction(FEED, stage.consumedInputs);
            fetch.planFluidPortions(stage, run.parallel);
            assertTrue(fetch.fitsPortion(o2, held, 16000));
            for (var port : List.of(FEED, OTHER_FEED)) {
                int need = run.parallel.limit(port, o2, run.remainingFluidsToLoad.get(o2));
                assertEquals(8000, need);
                var tank = new FluidSlotSyncHandler(new FluidTank(32000)).canFillSlot(true).canDrainSlot(true);
                var choice = MultiblockProcessAction.selectHatchCell(run, slots, o2, need, Map.of(), tank, false);
                assertNotNull(choice);
                assertSame(held, choice.slot.getStack());
                int moved = cell.drain(held, 32000, true).amount;
                assertEquals(8000, run.confirmFluidInput(port, o2, moved, null));
            }
            assertEquals(3210364, cell.getFluid(held).amount);
            assertEquals(48000, run.parallel.sharedReturnMb());
        }
    }

    @Test void halfFullInputRefillsTheSameQuantumTankBeforeUsingAnotherEmptyTank() {
        withFurnaces(false, () -> {
            var player = mc.thePlayer.inventory;
            var open = new ContainerChest(player, new InventoryBasic("hatch", false, 9));
            var quantum = new GasCell() {
                @Override public int getCapacity(ItemStack s) { return 64000000; }
            };
            var held = new ItemStack(quantum, 1, 32407);
            quantum.fill(held, fluid(OXYGEN, 3210364), true);
            player.setInventorySlotContents(9, new ItemStack(cell, 3, 32407));
            player.setInventorySlotContents(14, held);
            var slots = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(open, null, null);
            for (int level : new int[]{16000, 32000}) {
                setLevel(oxygen, fluid(OXYGEN, level));
                var fit = FluidGuiHelper.returnContainer(mc, slots, oxygen, Map.of(), true, held.copy());
                assertNotNull(fit);
                assertSame(held, fit.source().getStack());
                assertEquals(level, fit.unitMb());
                assertEquals(3210364 + level, quantum.getFluid(fit.filled()).amount);
                assertEquals(3210364, quantum.getFluid(held).amount);
            }
        });
    }

    @Test void memberStartsDuringPourAndEmptyCarrierReturnsBeforeCredit() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var open = new ContainerChest(bag, new InventoryBasic("hatch", false, 9));
        var port = mock(MultiblockWindow.class);
        when(port.container()).thenReturn(open);
        when(port.port()).thenReturn(MultiblockTransfers.Port.INPUT_HATCH);
        when(port.ownerActive(mc)).thenReturn(false, true);
        var backing = new FluidTank(32000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        var source = open.getSlot(26);
        var item = new DirectFluidInputTest.PortableTank();
        var cell = new ItemStack(item, 1, 32407);
        item.fill(cell, DirectFluidInputTest.fluid(10716), true);
        source.putStack(cell);
        var clicks = mock(GuiClickDriver.class);
        when(clicks.isIdle()).thenReturn(true);
        when(clicks.ensureCursorEmpty(mc, open, false, source)).thenAnswer(call -> {
            source.putStack(bag.getItemStack());
            bag.setItemStack(null);
            return true;
        });
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(open)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenReturn(true);
            var move = new MultiblockFluidClick(mc, clicks, port, tank, source, item.getFluid(cell),
                    null, 10716, false, 3000, true);
            source.putStack(null);
            bag.setItemStack(cell);
            assertEquals(0, move.advance(mc, clicks, false));
            item.drain(cell, 10716, true);
            assertEquals(0, move.afterClose(mc), "光标尚未归包时不补记也不重发");
            backing.setFluid(DirectFluidInputTest.fluid(7716));
            tank.setValue(backing.getFluid(), false, false);
            assertEquals(0, move.advance(mc, clicks, false));
            assertEquals(0, move.advance(mc, clicks, false));
            assertEquals(10716, move.advance(mc, clicks, false));
            assertEquals(10716, move.afterClose(mc), "高炉已消耗的 3000 L 也属于这次实投");
            assertNull(bag.getItemStack());
            assertSame(cell, source.getStack());
            assertNull(item.getFluid(cell));
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(1));
        }
    }

    private static WorldStation furnace(int side, int z) {
        return WorldStation.gtMultiblock(OUT.offset(side * 2, 0, z), "gt.recipe.blastfurnace", "EBF",
                3, 1000, 2801, false, List.of(), List.of(OUT.offset(side, 0, 0)), List.of(OUT),
                List.of(OUT.offset(side * 2, 0, 0)), List.of(OUT.offset(side * 2, 3, 0)));
    }

    private final WorldStation a = furnace(1, -1), b = furnace(1, 1);
    private final WorldStation c = furnace(-1, -1), d = furnace(-1, 1);
    private final Minecraft mc = mock(Minecraft.class);
    private final List<BlockPos3> visited = new ArrayList<>();
    private final InventoryBasic bus = new InventoryBasic("shared", false, 9);
    private boolean working, otherWorking;
    private boolean sameParts = true;
    private final FluidSlotSyncHandler oxygen = new FluidSlotSyncHandler(new FluidTank(32000))
            .canDrainSlot(true).canFillSlot(true);
    private final FluidSlotSyncHandler otherOxygen = new FluidSlotSyncHandler(new FluidTank(32000))
            .canDrainSlot(true).canFillSlot(true);
    private final List<Integer> pours = new ArrayList<>();
    private int consumeAfterPour;
    private String carrier = "original";
    private final FluidSlotSyncHandler gas = new FluidSlotSyncHandler(new FluidTank(32000))
            .canDrainSlot(true).canFillSlot(false);
    private final GasCell cell = new GasCell() {
        @Override public int getCapacity(ItemStack s) {
            return carrier.equals("quantum") ? 64000000 : super.getCapacity(s);
        }
    };
    private final Item dust = new Item();
    private short transaction;
    private int shifts;

    @ParameterizedTest
    @CsvSource({"INPUT_BUS,186,16,1435", "INPUT_HATCH,50,132,40"})
    void busyBlastInputSurvivesSeparatedWindowLosses(MultiblockTransfers.Port port, int t1, int t2, int t3) {
        var input = port == MultiblockTransfers.Port.INPUT_BUS ? a.inputBuses.get(0) : FEED;
        withFurnaces(false, () -> {
            var player = mc.thePlayer;
            player.posX = input.x;
            player.inventoryContainer = new ContainerChest(player.inventory, new InventoryBasic("inventory", false, 9));
            var action = new MachineRecoveryHarvestAction(List.of(a.pos, b.pos), ItemKey.fluid("sulfurdioxide"));
            working = true;
            assertEquals(RUNNING, action.tick(mc));
            // #143 的 8/10/12 号窗、#145 的 99/1/3 号窗。退回 window 0 后不再反复抢开输入口。
            for (int duration : new int[]{t1, t2, t3}) {
                assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                for (int i = 0; i < duration; i++) assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                player.openContainer = player.inventoryContainer;
                assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            }
            assertEquals(List.of(input), visited);
            working = false;
            var status = RUNNING;
            for (int i = 0; i < 120 && status == RUNNING; i++) status = action.tick(mc);
            assertEquals(DONE, status, action::getFailureReason);
            assertEquals(List.of(input, input), visited.subList(0, 2));
            assertEquals(5, visited.size());
            assertEquals(0, action.getItemsExtracted());
            assertTrue(action.takeRecoveredOutputs().isEmpty());
            assertNull(player.inventory.getItemStack());
            verifyNoInteractions(mc.playerController);
        });
    }

    private MachineRecoveryHarvestAction waitAtFeed() {
        mc.thePlayer.posX = FEED.x;
        var action = new MachineRecoveryHarvestAction(List.of(a.pos, b.pos), TARGET);
        working = true;
        // 选中目标、开窗、同步四刻后，开始累计控制器的加工等待。
        for (int i = 0; i < 6; i++) assertEquals(RUNNING, action.tick(mc));
        assertEquals(List.of(FEED), visited);
        return action;
    }

    @Test void closedHatchWaitsPastTimeoutAndCollectsOnceWhenIdle() {
        withFurnaces(false, () -> {
            var action = waitAtFeed();
            int limit = com.gtnhrts.RtsConfig.machineWaitTimeoutTicks;
            for (int i = 0; i < limit + 10; i++) {
                if (i == 50) mc.thePlayer.openContainer = null;
                assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            }
            assertEquals(List.of(FEED), visited);
            working = false;
            var status = RUNNING;
            for (int tick = 0; tick < 120 && status == RUNNING; tick++) status = action.tick(mc);
            assertEquals(DONE, status, action::getFailureReason);
            assertEquals(5, visited.size());
            verifyNoInteractions(mc.playerController);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"cursor", "link", "tile", "controller", "window", "protected", "cancel"})
    void waitingAtClosedHatchDoesNotTakeOverAfterInterruption(String reason) {
        withFurnaces(false, () -> {
            var action = waitAtFeed();
            var player = mc.thePlayer;
            assertEquals(RUNNING, action.tick(mc));
            player.openContainer = null;
            assertEquals(RUNNING, action.tick(mc));
            switch (reason) {
                case "cursor" -> player.inventory.setItemStack(new ItemStack(cell));
                case "link" -> when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
                case "tile" -> when(mc.theWorld.getTileEntity(FEED.x, FEED.y, FEED.z)).thenReturn(mock(TileEntity.class));
                case "window" -> {
                    player.openContainer = new ContainerChest(player.inventory, bus);
                    player.openContainer.windowId = 9;
                }
                case "controller" -> sameParts = false;
                case "protected" -> when(StationRegistry.get().getRecoveryStation(b.pos)).thenReturn(null);
                case "cancel" -> action.cancel(mc);
            }
            working = false;
            if (reason.equals("protected")) {
                assertEquals(RUNNING, action.tick(mc));
                assertTrue(action.skippedMachines().contains(b.pos));
                assertEquals(0, action.getItemsExtracted());
                assertTrue(action.takeRecoveredOutputs().isEmpty());
            } else {
                assertEquals(reason.equals("cancel") ? DONE : FAILED, action.tick(mc));
            }
            assertEquals(List.of(FEED), visited);
            verifyNoInteractions(mc.playerController);
        });
    }

    private boolean consumeLastBatch;

    @ParameterizedTest @CsvSource({"25000,0", "26000,1000", "1000,1000", "0,0"})
    void finishedSplitFeedReconcilesAtRecoveryWithoutTakingCreditForConsumption(int level, int during) {
        withFurnaces(false, () -> {
            mc.thePlayer.posX = FEED.x;
            mc.thePlayer.inventory.setInventorySlotContents(9, new ItemStack(cell, 1, 32407));
            setLevel(oxygen, level == 0 ? null : fluid(OXYGEN, level));
            consumeLastBatch = level > 0 && level == during;
            var action = new MachineRecoveryHarvestAction(List.of(a.pos, b.pos), TARGET).withBalances(
                    List.of(new FluidBalance(FEED, a.pos, a.metaTileId, "oxygen", 0, 42000, 26000,
                            "", null, null, 1000)));
            working = true;
            var status = RUNNING;
            for (int i = 0; i < 180 && status == RUNNING; i++) {
                status = action.tick(mc);
                if (transaction == 1 && during > 0 && !consumeLastBatch && oxygen.getValue() != null)
                    setLevel(oxygen, fluid(OXYGEN, level - during));
                if (visited.size() > 1) working = false;
                confirmClicks();
            }
            assertEquals(DONE, status, action::getFailureReason);
            assertFalse(consumeLastBatch);
            assertSame(cell, mc.thePlayer.inventory.mainInventory[9].getItem());
            assertEquals(level - during, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertTrue(action.takeRecoveredOutputs().isEmpty());
            assertFalse(action.takeBalanceUpdate().get(0).pending());
            assertNull(mc.thePlayer.inventory.getItemStack());
        });
    }

    private RecoverySnapshot finishedSteel(int due, int otherDue, boolean completed, Path file) throws Exception {
        var powder = ItemKey.of("gregtech:gt.metaitem.01", 2306);
        var steel = ItemKey.of("gregtech:gt.metaitem.01", 11306);
        var o2 = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, a.machineId, 3, -1, 1700, false, false, 1200,
                List.of(IngredientSpec.consumed(powder, 1), IngredientSpec.consumed(o2, 1000)),
                null, false, steel, 1, List.of());
        var stage = new PlannedStage(0, recipe, a, 31, 31, Map.of(powder, 31, o2, 31000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        var group = MultiblockBatch.class.getDeclaredConstructor(PlannedStage.class, List.class);
        group.setAccessible(true);
        run.parallel = group.newInstance(stage, List.of(a, b, c, d));
        run.parallel.accepted(a.inputBuses.get(0), powder, 16);
        run.parallel.accepted(c.inputBuses.get(0), powder, 15);
        run.remainingItemsToLoad.put(powder, 0);
        run.initialHatchFluids.put(FEED, Map.of("oxygen", 0));
        run.initialHatchFluids.put(OTHER_FEED, Map.of("oxygen", 0));
        run.confirmFluidInput(FEED, o2, 10716, null);
        run.confirmFluidInput(FEED, o2, 5284 + due, null);
        run.confirmFluidInput(OTHER_FEED, o2, 10000, null);
        run.confirmFluidInput(OTHER_FEED, o2, 5000 + otherDue, null);
        assertEquals(31000 + due + otherDue, run.getPouredInputFluidMb("oxygen"));
        run.loadedOnce = true;
        run.collectedOutput = 31;
        mc.thePlayer.posX = FEED.x;
        var tank = new ItemStack(cell, 1, 32407);
        if (otherDue == 0) {
            cell.fill(tank, fluid(OXYGEN, carrier.equals("quantum") ? 3210364 : 716), true);
            if (carrier.equals("collected")) run.reclaimedOxygenTank = tank.copy();
            else if (!carrier.equals("missing")) run.partialHatchCarriers.put(FEED, tank.copy());
            if (carrier.equals("reserved")) run.committedFluidDemandMb.put("oxygen", 1);
        }
        mc.thePlayer.inventory.setInventorySlotContents(9, tank);
        setLevel(oxygen, fluid(OXYGEN, due));
        if (otherDue > 0) setLevel(otherOxygen, fluid(OXYGEN, otherDue));
        var runs = new ArrayList<>(List.of(run));
        if (carrier.equals("delivery")) {
            var item = ItemKey.of("test:plate");
            var press = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, -1, 20,
                    List.of(IngredientSpec.consumed(powder, 1)), null, false, item, 1, List.of());
            var line = new ActiveMachineRun(new PlannedStage(1, press, a, 1, 1, Map.of(powder, 1), List.of()), 0);
            var output = ProductionLine.PortBinding.generic(OUT.up(), ProductionLine.PortRole.OUTPUT_PORT);
            line.boundLine = ProductionLine.singleMachineProxy("line", "press", OUT.up(), List.of(), List.of(output), null);
            line.loadedOnce = true;
            line.remainingItemsToLoad.put(powder, 0);
            runs.add(line);
        }
        var stages = runs.stream().map(r -> r.stage).toList();
        var job = spy(new ProductionJob(ProductionPlan.ok(steel, 31, stages, Map.of(), Map.of(), null)));
        doReturn(runs).when(job).getRunningRunsSnapshot();
        doReturn(completed).when(job).isStageCompleted(0);
        var checkpoint = RecoverySnapshot.class.getDeclaredMethod("checkpointJob", Minecraft.class, boolean.class, ProductionJob.class);
        checkpoint.setAccessible(true);
        var order = new RecoverySnapshot(steel, 31, 0, false, List.of(), 1);
        var saved = (RecoverySnapshot) checkpoint.invoke(order, mc, false, job);
        JobRecoveryManager.writeSnapshot(file.toFile(), saved);
        var restored = JobRecoveryManager.readSnapshot(file.toFile());
        assertEquals(saved.fluidBalances, restored.fluidBalances);
        assertEquals(carrier.equals("delivery"), restored.awaitsDelivery());
        if (restored.awaitsDelivery()) {
            var receive = RecoverySnapshot.class.getDeclaredMethod("deliveriesReceived");
            receive.setAccessible(true);
            restored = (RecoverySnapshot) receive.invoke(restored);
            assertFalse(restored.awaitsDelivery());
            assertEquals(saved.fluidBalances, restored.fluidBalances);
        }
        assertEquals(0, restored.computeRemaining(0));
        assertEquals(16000 + due, restored.fluidBalances.get(0).poured());
        return restored;
    }

    @Test void furnaceStartsBetweenQuantumTankClicks(@TempDir Path dir) {
        withFurnaces(false, () -> {
            carrier = "quantum";
            var file = dir.resolve("steel");
            var saved = assertDoesNotThrow(() -> finishedSteel(16000, 0, false, file));
            consumeAfterPour = 1000;
            var end = recover(saved, file, DONE);
            assertEquals(List.of(16000, 1000), pours);
            assertNull(oxygen.getValue());
            assertNull(mc.thePlayer.inventory.getItemStack());
            assertEquals(3225364, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertFalse(end.fluidBalances.get(0).pending());
        });
    }

    @ParameterizedTest @CsvSource({"26000,0,26716,true", "26000,1000,25716,false", "1000,1000,716,false",
            "500,1000,216,true", "284,1000,0,false"})
    void savedOriginalTankReclaimsOnlyTheNetOxygen(int due, int consumed, int left, boolean completed, @TempDir Path dir) {
        withFurnaces(false, () -> {
            var file = dir.resolve("steel");
            var saved = assertDoesNotThrow(() -> finishedSteel(due, 0, completed, file));
            consumeAfterPour = consumed;
            var end = recover(saved, file, DONE);
            assertEquals(List.of(716), pours);
            assertEquals(left, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertFalse(end.fluidBalances.get(0).pending());
            assertNull(oxygen.getValue());
            assertNull(mc.thePlayer.inventory.getItemStack());
            assertEquals(0, end.computeRemaining(0));
            assertTrue(collected.isEmpty());
            assertEquals(2, transaction);
        });
    }

    @ParameterizedTest @ValueSource(strings = {"changed", "reserved", "missing", "empty", "collected",
            "delivery", "queuedTank", "queuedOxygen"})
    void recoveryUsesOnlyAvailableOriginalOrDirectContainer(String mode, @TempDir Path dir) {
        withFurnaces(false, () -> {
            carrier = mode;
            var file = dir.resolve("steel");
            var saved = assertDoesNotThrow(() -> finishedSteel(26000, 0, false, file));
            var bag = mc.thePlayer.inventory;
            if (mode.equals("changed")) bag.mainInventory[9].getTagCompound().setString("label", "another");
            if (mode.equals("empty")) bag.setInventorySlotContents(10, new ItemStack(cell, 1, 32407));
            if (mode.equals("empty") || mode.equals("collected") || mode.equals("delivery")) {
                var end = recover(saved, file, DONE);
                assertFalse(end.fluidBalances.get(0).pending());
                assertEquals(List.of(716), pours);
                assertEquals(26716, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            } else {
                var action = new MachineRecoveryHarvestAction(saved);
                if (mode.equals("queuedTank")) action.reserveForOtherOrders(Map.of(ItemKeyAdapter.fromStack(bag.mainInventory[9]), 1));
                if (mode.equals("queuedOxygen")) action.reserveForOtherOrders(Map.of(ItemKey.fluid("oxygen"), 1));
                for (int i = 0; i < 20; i++) assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                assertNull(mc.thePlayer.openContainer);
                assertEquals(26000, oxygen.getValue().amount);
                assertEquals(716, cell.getFluid(bag.mainInventory[9]).amount);
                assertNull(action.takeBalanceUpdate());
                verifyNoInteractions(mc.playerController);
                action.cancel(mc);
            }
        });
    }

    @Test void recoveredTankSurvivesRestartBetweenBothOxygenReturns(@TempDir Path dir) {
        withFurnaces(false, () -> {
            var file = dir.resolve("steel");
            var saved = assertDoesNotThrow(() -> finishedSteel(716, 26000, false, file));
            var half = recover(saved, file, RUNNING);
            assertFalse(half.fluidBalances.get(0).pending());
            assertEquals(26000, half.fluidBalances.get(1).due());
            assertTrue(pours.isEmpty());
            var end = recover(half, file, DONE);
            assertEquals(List.of(716), pours);
            assertEquals(26716, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertTrue(end.fluidBalances.stream().noneMatch(FluidBalance::pending));
            assertEquals(0, end.computeRemaining(0));
            assertTrue(collected.isEmpty());
            assertEquals(4, transaction);
        });
    }

    @Test void filledCellStillAwaitingDrainVerificationIsNotAnIdleWindowLoss() {
        withFurnaces(false, () -> {
            var player = mc.thePlayer;
            player.posX = FEED.x;
            player.inventory.setInventorySlotContents(9, new ItemStack(cell, 1, 32407));
            setLevel(oxygen, fluid(OXYGEN, 4716));
            var action = new MachineRecoveryHarvestAction(List.of(a.pos, b.pos), TARGET).withBalances(
                    List.of(new FluidBalance(FEED, a.pos, a.metaTileId, "oxygen", 0, 10716, 4716)));
            for (int i = 0; i < 40 && transaction < 2; i++) {
                assertEquals(RUNNING, action.tick(mc));
                confirmClicks();
            }
            assertEquals(2, transaction);
            assertNull(player.inventory.getItemStack());
            assertEquals(4716, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            working = true;
            player.openContainer = null;
            var state = RUNNING;
            for (int tick = 0; tick < MultiblockTransfers.WAIT_TICKS && state == RUNNING; tick++)
                state = action.tick(mc);
            assertEquals(FAILED, state);
            assertNull(action.takeBalanceUpdate());
            assertEquals(List.of(FEED), visited);
            assertEquals(2, transaction);
        });
    }

    @ParameterizedTest
    @CsvSource({"0,2,false,true", "0,3,false,false", "0,2,true,false", "2000,2,false,false", "-1,2,false,false"})
    void sharedBusAlwaysClearsButOnlyVerifiedDustCounts(int gasDue, int amount, boolean otherBusy,
                                                              boolean credit) {
        var extra = new ItemStack(new Item(), amount, 2548);
        var key = ItemKeyAdapter.fromStack(extra);
        bus.setInventorySlotContents(0, extra);
        withFurnaces(otherBusy, () -> {
            var balance = new FluidBalance(FEED, a.pos, a.metaTileId, "oxygen", 0, 6000, 0);
            if (gasDue >= 0) balance = balance.withBlastOutput(new BlastOutput(OUT, DRAIN, "sulfurdioxide", gasDue, key, 2));
            var action = new MachineRecoveryHarvestAction(List.of(a.pos, b.pos), ItemKey.of("test:nasa"))
                    .withBalances(List.of(balance));
            var status = RUNNING;
            for (int i = 0; i < 250 && status == RUNNING; i++) status = action.tick(mc);
            assertEquals(DONE, status, action::getFailureReason);
            assertEquals(4, visited.size(), action::getFailureReason);
            assertEquals(OUT, visited.get(3));
            assertTrue(visited.contains(DRAIN));
            assertEquals(credit ? Map.of(key, 2) : Map.of(), action.takeRecoveredOutputs());
            assertNull(bus.getStackInSlot(0));
            assertEquals(amount, MachineTransfer.carried(mc.thePlayer.inventory, new ItemStack(extra.getItem(), 1, 2548)));
            assertEquals(0, action.takeReceivedTarget());
            assertEquals(1, shifts);
            if (gasDue >= 0) assertNull(action.takeBalanceUpdate().get(0).blast());
        });
    }

    @Test void fewLitresUseOneCellAndLeaveTheRestOfTheRunningHatch() {
        withFurnaces(false, () -> {
            working = true;
            when(StationRegistry.get().getAllDiscoveredSortedByDistance(any())).thenReturn(List.of(a));
            var small = new GasCell() {
                @Override public int getCapacity(ItemStack stack) { return 1000; }
            };
            var bag = mc.thePlayer.inventory;
            bag.setInventorySlotContents(9, new ItemStack(cell, 1, 32407));
            bag.setInventorySlotContents(10, new ItemStack(small, 1, 32407));
            setLevel(gas, fluid(SO2, 32000));
            var search = MachineRecoveryHarvestAction.findMaterials(a.pos, TARGET, 4, Map.of());
            var status = RUNNING;
            for (int tick = 0; tick < 100 && status == RUNNING; tick++) {
                status = search.tick(mc);
                confirmClicks();
            }
            assertEquals(DONE, status, search::getFailureReason);
            assertEquals(List.of(DRAIN), visited);
            assertEquals(31000, gas.getValue().amount);
            assertEquals(1000, JobRecoveryManager.countTargetInInventory(mc, TARGET));
            assertNull(cell.getFluid(bag.getStackInSlot(9)));
            assertEquals(0, search.takeReceivedTarget());
            assertTrue(search.takeRecoveredOutputs().isEmpty());
        });
    }

    @Test void searchLeavesUnrelatedSharedOutputsAndMovesOnWhileControllerRuns() {
        withFurnaces(true, () -> {
            working = true;
            var other = new ItemStack(dust, 11, 2548);
            bus.setInventorySlotContents(0, other);
            setLevel(gas, fluid(SO2, 7000));
            var search = MachineRecoveryHarvestAction.findMaterials(a.pos, ItemKey.fluid("water"), 4, Map.of());
            var status = RUNNING;
            for (int i = 0; i < 100 && status == RUNNING; i++) status = search.tick(mc);
            assertEquals(DONE, status, search::getFailureReason);
            assertEquals(DRAIN, visited.get(0));
            assertEquals(List.of(DRAIN), visited, "没有水的证据，不打开物品总线或供氧口");
            assertEquals(7000, gas.getValue().amount);
            assertSame(other, bus.getStackInSlot(0));
            assertEquals(0, transaction);
            assertTrue(search.takeRecoveredOutputs().isEmpty());
        });
    }

    private static final Fluid OXYGEN = new Fluid("oxygen"), SO2 = new Fluid("sulfurdioxide");
    private static final ItemKey TARGET = ItemKey.fluid("sulfurdioxide");

    private static FluidStack fluid(Fluid type, int amount) {
        var stack = mock(FluidStack.class);
        stack.amount = amount;
        when(stack.getFluid()).thenReturn(type);
        when(stack.copy()).thenAnswer(i -> fluid(type, stack.amount));
        when(stack.isFluidEqual(any(FluidStack.class))).thenAnswer(i -> i.<FluidStack>getArgument(0).getFluid() == type);
        return stack;
    }

    private static class GasCell extends DirectFluidInputTest.PortableTank {
        @Override public int getCapacity(ItemStack stack) { return 32000; }

        @Override public FluidStack drain(ItemStack stack, int amount, boolean commit) {
            var type = getFluid(stack).getFluid();
            return fluid(type, super.drain(stack, amount, commit).amount);
        }

        @Override public FluidStack getFluid(ItemStack stack) {
            if (!stack.hasTagCompound()) return null;
            var tag = stack.getTagCompound();
            return fluid(tag.getBoolean("oxygen") ? OXYGEN : SO2, tag.getInteger("amount"));
        }

        @Override public int fill(ItemStack stack, FluidStack f, boolean commit) {
            if (getFluid(stack) != null && !getFluid(stack).isFluidEqual(f)) return 0;
            int amount = super.fill(stack, f, commit);
            if (commit) stack.getTagCompound().setBoolean("oxygen", f.getFluid() == OXYGEN);
            return amount;
        }
    }

    private static void setLevel(FluidSlotSyncHandler slot, FluidStack value) {
        ((FluidTank) slot.getFluidTank()).setFluid(value);
        slot.setValue(value, false, false);
    }

    // 调用与派工、TaskManager 相同的包内快照入口，避免直接写入已收齐的凭据。
    private RecoverySnapshot loadedPair(ItemKey byproduct, boolean checked) throws ReflectiveOperationException {
        var powder = ItemKey.of("gregtech:gt.metaitem.01", 2834);
        var o2 = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("roast", RecipeStep.Kind.GT_MACHINE, a.machineId, 3, -1, 1700, false, false, 1200,
                List.of(IngredientSpec.consumed(powder, 1), IngredientSpec.consumed(o2, 3000)),
                null, false, TARGET, 2000, List.of(new RecipeStep.ItemAmount(byproduct, 1)));
        var stage = new PlannedStage(0, recipe, a, 2, 4000, Map.of(powder, 2, o2, 6000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        var group = MultiblockBatch.class.getDeclaredConstructor(PlannedStage.class, List.class);
        group.setAccessible(true);
        run.parallel = group.newInstance(stage, List.of(a, b));
        run.externalOutputPorts.add(OUT);
        if (checked) {
            assertNull(bus.getStackInSlot(0));
            run.recordEmptyBeforeLoad(OUT);
        }
        var input = a.inputBuses.get(0);
        run.loadedBusItems.put(input, Map.of(powder, 2));
        run.remainingItemsToLoad.put(powder, 0);
        run.parallel.accepted(input, powder, 2);
        assertEquals(6000, run.confirmFluidInput(FEED, o2, 10716, null));
        var balances = JobRecoveryManager.class.getDeclaredMethod("balances", List.class);
        balances.setAccessible(true);
        var snapshot = new RecoverySnapshot(TARGET, 4000, 0, false, JobRecoveryManager.collectInFlightPositions(List.of(run)), 1);
        return update(snapshot, (List<?>) balances.invoke(null, List.of(run)), 0);
    }

    private static RecoverySnapshot update(RecoverySnapshot snapshot, List<?> balances, int received)
            throws ReflectiveOperationException {
        var save = RecoverySnapshot.class.getDeclaredMethod("withFluidBalances", List.class);
        var credit = RecoverySnapshot.class.getDeclaredMethod("receivedTarget", int.class);
        save.setAccessible(true);
        credit.setAccessible(true);
        return (RecoverySnapshot) credit.invoke(save.invoke(snapshot, balances), received);
    }

    private final Map<ItemKey, Integer> collected = new java.util.HashMap<>();

    private void confirmClicks() {
        var receipts = ClickReceipts.live();
        if (!receipts.unsettled()) return;
        var open = mc.thePlayer.openContainer;
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), open, open.windowId));
        receipts.reset();
        // #130 先确认并清掉本轮回执，再关窗，下一刻才允许回收动作结账。
        if (OUT.equals(visited.get(visited.size() - 1))) mc.thePlayer.openContainer = null;
    }

    private RecoverySnapshot recover(RecoverySnapshot saved, Path file, IExecutionStep.Status expected) {
        var action = new MachineRecoveryHarvestAction(saved);
        var status = RUNNING;
        for (int tick = 0; tick < 300 && status == RUNNING; tick++) {
            // 在收到前 2000 L、即将访问共用输出总线时模拟离线。重启必须从已保存的实收继续。
            if (expected == RUNNING && (visited.contains(OUT) || saved.fluidBalances.size() == 2
                    && !saved.fluidBalances.get(0).pending() && saved.fluidBalances.get(1).pending())) break;
            status = action.tick(mc);
            confirmClicks();
            var change = action.takeBalanceUpdate();
            int received = action.takeReceivedTarget();
            var outputs = action.takeRecoveredOutputs();
            assertEquals(outputs.getOrDefault(TARGET, 0), received);
            outputs.forEach((item, count) -> collected.merge(item, count, Math::addExact));
            if (change == null && received == 0) continue;
            assertNull(mc.thePlayer.inventory.getItemStack());
            var previous = saved;
            saved = assertDoesNotThrow(() -> update(previous, change == null ? previous.fluidBalances : change, received));
            JobRecoveryManager.writeSnapshot(file.toFile(), saved);
            var restored = JobRecoveryManager.readSnapshot(file.toFile());
            assertNotNull(restored);
            assertEquals(saved.fluidBalances, restored.fluidBalances);
            assertEquals(saved.computeRemaining(0), restored.computeRemaining(0));
            saved = restored;
        }
        assertEquals(expected, status, () -> action.getFailureReason() + " visits=" + visited + " clicks=" + transaction);
        if (status == RUNNING) action.cancel(mc);
        assertNull(action.takeBalanceUpdate());
        assertEquals(0, action.takeReceivedTarget());
        assertTrue(action.takeRecoveredOutputs().isEmpty());
        return saved;
    }

    @ParameterizedTest
    @CsvSource({"true,2,0,true", "true,3,0,false", "true,2,1,false", "true,2,2,false", "false,2,0,false"})
    void drainReceiptsSurviveRestartBeforeClaimingSharedBus(boolean checked, int amount, int busyPass,
                                                            boolean credit, @TempDir Path dir) {
        withFurnaces(busyPass == 1, () -> {
            var extra = new ItemStack(dust, amount, 2548);
            var key = ItemKeyAdapter.fromStack(extra);
            var start = assertDoesNotThrow(() -> loadedPair(key, checked));
            assertEquals(4716, start.fluidBalances.get(0).due());
            var proof = start.fluidBalances.get(0).blast();
            assertEquals(checked ? new BlastOutput(OUT, DRAIN, "sulfurdioxide", 4000, key, 2) : null, proof);
            var bag = mc.thePlayer.inventory;
            for (int i = 9; i < 12; i++) bag.setInventorySlotContents(i, new ItemStack(cell, 1, 32407));
            bus.setInventorySlotContents(0, extra.copy());
            setLevel(oxygen, fluid(OXYGEN, 4716));
            setLevel(gas, fluid(SO2, 2000));
            var path = dir.resolve("recovery");
            var half = recover(start, path, RUNNING);
            assertFalse(half.fluidBalances.get(0).pending());
            if (checked) assertEquals(2000, half.fluidBalances.get(0).blast().remainingMb());
            else assertNull(half.fluidBalances.get(0).blast());
            assertEquals(2000, half.computeRemaining(0));
            assertEquals(Map.of(TARGET, 2000), collected);
            assertEquals(4716, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertEquals(2000, JobRecoveryManager.countTargetInInventory(mc, TARGET));
            assertEquals(0, shifts);
            assertEquals(amount, bus.getStackInSlot(0).stackSize);
            assertNull(oxygen.getValue());
            assertNull(gas.getValue());

            setLevel(gas, fluid(SO2, 2000));
            otherWorking = busyPass == 2;
            var end = recover(half, path, DONE);
            assertEquals(0, end.computeRemaining(0));
            assertEquals(4000, JobRecoveryManager.countTargetInInventory(mc, TARGET));
            assertEquals(4716, JobRecoveryManager.countTargetInInventory(mc, ItemKey.fluid("oxygen")));
            assertEquals(credit ? Map.of(TARGET, 4000, key, 2) : Map.of(TARGET, 4000), collected);
            assertEquals(1, shifts);
            assertEquals(amount, MachineTransfer.carried(bag, extra));
            assertNull(bus.getStackInSlot(0));
            assertNull(bag.getItemStack());
            assertNull(gas.getValue());
            assertEquals(6 + shifts, transaction);
            if (credit || busyPass != 0) {
                otherWorking = false;
                assertNull(end.fluidBalances.get(0).blast());
                // 再出现同种物品也要腾出总线。只能作旧货收进背包，不能再次算成已制副产物。
                bus.setInventorySlotContents(0, extra.copy());
                var again = recover(end, path, DONE);
                assertEquals(0, again.computeRemaining(0));
                assertEquals(8, transaction);
                assertEquals(2, shifts);
                assertEquals(2 * amount, MachineTransfer.carried(bag, extra));
                assertNull(bus.getStackInSlot(0));
                assertEquals(credit ? Map.of(TARGET, 4000, key, 2) : Map.of(TARGET, 4000), collected);
            }
        });
    }

    private void withFurnaces(boolean otherBusy, Runnable test) {
        var all = List.of(a, b, c, d);
        var registry = mock(StationRegistry.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var player = mc.thePlayer;
        player.posX = OUT.x;
        player.posY = OUT.y;
        player.posZ = OUT.z;
        player.inventory = new InventoryPlayer(player);
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        var receipts = ClickReceipts.live();
        receipts.reset();
        ClickReceipts.enterDispatch();
        var tile = mock(TileEntity.class);
        try (var loader = mockStatic(Loader.class);
             var stations = mockStatic(StationRegistry.class);
             var gt = mockStatic(GtMachineInspector.class);
             var items = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var ports = mockStatic(MultiblockWindow.class);
             var tanks = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
                 var pos = (BlockPos3) context.arguments().get(0);
                 visited.add(pos);
                 when(walk.tick(mc)).thenAnswer(call -> {
                     var inv = pos.equals(OUT) ? bus : new InventoryBasic("port", false, 9);
                     player.openContainer = new ContainerChest(player.inventory, inv);
                     player.openContainer.windowId = visited.size();
                     return DONE;
                 });
             })) {
            items.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("gregtech:gt.metaitem.01");
            items.when(() -> ItemKeyAdapter.getCachedRegistryId(dust)).thenReturn("gregtech:gt.metaitem.01");
            stations.when(StationRegistry::get).thenReturn(registry);
            when(registry.getAllDiscoveredSortedByDistance(any())).thenReturn(all);
            when(mc.theWorld.blockExists(anyInt(), anyInt(), anyInt())).thenReturn(true);
            when(mc.theWorld.getTileEntity(anyInt(), anyInt(), anyInt())).thenReturn(tile);
            for (var s : all) {
                when(registry.getRecoveryStation(s.pos)).thenReturn(s);
                var controller = mock(TileEntity.class);
                when(mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z)).thenReturn(controller);
                var activity = gt.<Boolean>when(() -> GtMachineInspector.observedActivity(controller, s.metaTileId));
                if (s == c && otherBusy) activity.thenReturn(true, false);
                else activity.thenAnswer(call -> s == c && otherWorking);
            }
            gt.when(() -> GtMachineInspector.inspectSlotLayout(tile)).thenReturn(
                    new GtMachineInspector.SlotLayout(1, 1, 0, 1, -1, -1));
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenCallRealMethod();
            windows.when(() -> HeadlessContainerHelper.isServerContainerOpen(mc)).thenCallRealMethod();
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(i -> {
                player.openContainer = null;
                return null;
            });
            tanks.when(() -> FluidGuiHelper.findFluidHandlers(any())).thenAnswer(call -> {
                var pos = visited.get(visited.size() - 1);
                if (pos.equals(FEED)) return List.of(oxygen);
                if (pos.equals(OTHER_FEED)) return List.of(otherOxygen);
                return pos.equals(DRAIN) || pos.equals(OTHER_FEED.offset(0, 3, 0)) ? List.of(gas) : List.of();
            });
            tanks.when(() -> FluidGuiHelper.clickFluidSlot(any(), anyBoolean())).thenAnswer(call -> {
                var tank = call.getArgument(0, FluidSlotSyncHandler.class);
                assertEquals(tank == gas ? DRAIN : tank == oxygen ? FEED : OTHER_FEED, visited.get(visited.size() - 1));
                var held = player.inventory.getItemStack();
                var item = (GasCell) held.getItem();
                if (tank.canFillSlot() && item.getFluid(held) != null && tank.getValue().amount < 32000) {
                    int poured = item.drain(held, 32000 - tank.getValue().amount, true).amount;
                    pours.add(poured);
                    int live = tank.getValue().amount + poured - consumeAfterPour;
                    consumeAfterPour = 0;
                    setLevel(tank, live == 0 ? null : fluid(OXYGEN, live));
                    return true;
                }
                if (tank == oxygen && consumeLastBatch) {
                    assertEquals(1000, tank.getValue().amount);
                    consumeLastBatch = false;
                } else {
                    int before = tank.getValue().amount;
                    int taken = item.fill(held, tank.getValue(), true);
                    assertTrue(taken > 0);
                    if (taken < before) {
                        setLevel(tank, fluid(tank.getValue().getFluid(), before - taken));
                        return true;
                    }
                }
                setLevel(tank, null);
                return true;
            });
            ports.when(() -> MultiblockWindow.capture(eq(mc), any(), any(), anyList())).thenAnswer(call -> {
                var port = mock(MultiblockWindow.class);
                when(port.valid(mc)).thenReturn(true);
                when(port.sameParts(mc)).thenAnswer(i -> sameParts);
                when(port.ownedInput()).thenReturn(true);
                when(port.ownerActive(mc)).thenAnswer(i -> working);
                when(port.port()).thenReturn(call.getArgument(2));
                return port;
            });
            when(mc.playerController.windowClick(anyInt(), anyInt(), eq(0), anyInt(), same(player))).thenAnswer(call -> {
                int index = call.getArgument(1), mode = call.getArgument(3);
                var window = player.openContainer;
                assertEquals(window.windowId, (int) call.getArgument(0));
                if (mode == 1) {
                    assertEquals(OUT, visited.get(visited.size() - 1));
                    shifts++;
                } else {
                    assertEquals(0, mode);
                    assertSame(player.inventory, window.getSlot(index).inventory);
                }
                var result = window.slotClick(index, 0, mode, player);
                receipts.sent(link, window.windowId, index, 0, mode, ++transaction);
                receipts.confirmed(link, window.windowId, transaction, true);
                return result;
            });
            test.run();
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }
}
