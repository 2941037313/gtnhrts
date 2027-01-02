package com.gtnhrts.production.execution;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GtCircuitHelper;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.FluidDisposeAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MultiblockProcessAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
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
import net.minecraft.tileentity.TileEntityChest;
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
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlastFeedDispatchTest {
    @Test void exhaustedOxygenClearsOnlyTheMatchingHatchDebt() {
        var balance = new JobRecoveryManager.FluidBalance(RIGHT, A.pos, A.metaTileId, "oxygen", 0, 32000, 5000);
        assertSame(balance, balance.emptyInput(LEFT, A));
        assertSame(balance, balance.emptyInput(RIGHT, B));
        assertFalse(balance.emptyInput(RIGHT, A).pending());
        var previous = new JobRecoveryManager.FluidBalance(RIGHT, A.pos, A.metaTileId, "oxygen", 1000, 32000, 5000);
        assertSame(previous, previous.emptyInput(RIGHT, A));
    }

    private static final String MAP = "gt.recipe.blastfurnace";
    private static final ItemKey OXYGEN = ItemKey.fluid("oxygen");
    private static final ItemKey GAS = ItemKey.fluid("sulfurdioxide");
    private static final ItemKey POWDER = ItemKey.of("gregtech:gt.metaitem.01", 2834);
    private static final ItemKey EXTRA = ItemKey.of("gregtech:gt.metaitem.01", 2548);
    private static final ItemKey DUST = ItemKey.of("gregtech:gt.metaitem.01", 2306);
    private static final ItemKey INGOT = ItemKey.of("gregtech:gt.metaitem.01", 11306);
    private static final RecipeStep STEEL = new RecipeStep("gt:gt.recipe.blastfurnace:5:gregtech:gt.metaitem.01@11306",
            RecipeStep.Kind.GT_MACHINE, MAP, 3, 11, 1700, false, false, 1200,
            List.of(IngredientSpec.consumed(DUST, 1), IngredientSpec.circuit(11),
                    IngredientSpec.consumed(OXYGEN, 1000)), null, false, INGOT, 1, List.of());
    private static final RecipeStep ROAST = new RecipeStep("gt:gt.recipe.blastfurnace:20:fluid:sulfurdioxide@0",
            RecipeStep.Kind.GT_MACHINE, MAP, 3, -1, 1700, false, false, 1200,
            List.of(IngredientSpec.consumed(POWDER, 1), IngredientSpec.consumed(OXYGEN, 3000)),
            null, false, GAS, 2000, List.of(new RecipeStep.ItemAmount(EXTRA, 1)));
    private static final BlockPos3 OUT = new BlockPos3(3540, 102, 667);
    private static final BlockPos3 RIGHT = new BlockPos3(3542, 102, 667);
    private static final BlockPos3 LEFT = new BlockPos3(3538, 102, 667);
    private static final BlockPos3 DRAIN = RIGHT.offset(0, 3, 0);
    private static final BlockPos3 STORE = OUT.offset(15, 0, 0);
    private final FluidSlotSyncHandler storage = new FluidSlotSyncHandler(new FluidTank(64000));

    private static WorldStation furnace(BlockPos3 hatch, int z) {
        return WorldStation.gtMultiblock(new BlockPos3(hatch.x, 102, z), MAP, "EBF", 3, 1000, 2801, false,
                List.of("gt:fl_in_mb=32000"), List.of(new BlockPos3((hatch.x + OUT.x) / 2, 102, 667)),
                List.of(OUT), List.of(hatch), List.of(hatch.offset(0, 3, 0)));
    }

    private static final WorldStation A = furnace(RIGHT, 666), B = furnace(RIGHT, 668);
    private static final WorldStation D = furnace(LEFT, 668), C = furnace(LEFT, 666);
    private static final List<WorldStation> ALL = List.of(A, B, D, C);
    private final Minecraft mc = mock(Minecraft.class);
    private final List<BlockPos3> visits = new ArrayList<>();
    private final List<Integer> pours = new ArrayList<>();
    private record Refund(BlockPos3 hatch, int amount) {}
    private final List<Refund> refunds = new ArrayList<>();
    private Runnable onOpen, beforeClick, onDrain;
    private Runnable afterDeposit;
    private Runnable afterDrain;
    private String delayed;
    private int delay;
    private Runnable sync;
    private short transaction;
    private int windowNumber = 92;
    private final StationRegistry registry = mock(StationRegistry.class);
    private final StorageAccessConfig access = mock(StorageAccessConfig.class);
    private MockedStatic<Minecraft> client;
    private MockedStatic<StationRegistry> stations;
    private MockedStatic<StorageAccessConfig> rules;
    private MockedStatic<GtMachineInspector> gt;
    private MockedStatic<ItemKeyAdapter> adapter;
    private final Cell aluminium = new PortableTank();
    private int quartzCapacity = 32000;
    private final Cell quartz = new PortableTank() {
        @Override public int getCapacity(ItemStack stack) { return quartzCapacity; }
    };

    private static class PortableTank extends Cell {
        @Override public int fill(ItemStack stack, FluidStack fluid, boolean commit) {
            if (stack.stackSize != 1 || fluid == null) return 0;
            var held = getFluid(stack);
            if (held == null) return super.fill(stack, fluid, commit);
            if (!held.isFluidEqual(fluid)) return 0;
            int added = Math.min(getCapacity(stack) - held.amount, fluid.amount);
            if (commit) stack.getTagCompound().setInteger("amount", held.amount + added);
            return added;
        }
        @Override public FluidStack drain(ItemStack stack, int amount, boolean commit) {
            var fluid = getFluid(stack);
            if (stack.stackSize != 1 || fluid == null || amount <= 0) return null;
            int drained = Math.min(fluid.amount, amount);
            if (commit && drained == fluid.amount) stack.setTagCompound(null);
            else if (commit) stack.getTagCompound().setInteger("amount", fluid.amount - drained);
            return oxygen(drained);
        }
    }

    private final Cell ordinary = new Cell() {
        @Override public int getCapacity(ItemStack stack) { return 1000; }
    };

    private static class Cell extends Item implements IFluidContainerItem {
        private static final Fluid O2 = new Fluid("oxygen");

        @Override public int getCapacity(ItemStack stack) { return 32000; }
        @Override public FluidStack getFluid(ItemStack stack) {
            return stack.hasTagCompound() ? oxygen(stack.getTagCompound().getInteger("amount")) : null;
        }
        static FluidStack oxygen(int amount) {
            var fluid = mock(FluidStack.class);
            fluid.amount = amount;
            when(fluid.getFluid()).thenReturn(O2);
            when(fluid.copy()).thenAnswer(call -> oxygen(fluid.amount));
            when(fluid.isFluidEqual(any(FluidStack.class))).thenAnswer(call ->
                    ((FluidStack) call.getArgument(0)).getFluid() == O2);
            return fluid;
        }
        @Override public int fill(ItemStack stack, FluidStack fluid, boolean commit) {
            if (stack.hasTagCompound() || fluid.getFluid() != O2) return 0;
            int amount = Math.min(getCapacity(stack), fluid.amount);
            if (commit) {
                stack.setTagCompound(new NBTTagCompound());
                stack.getTagCompound().setInteger("amount", amount);
            }
            return amount;
        }
        @Override public FluidStack drain(ItemStack stack, int amount, boolean commit) {
            var fluid = getFluid(stack);
            if (fluid == null || amount < fluid.amount) return null;
            if (commit) stack.setTagCompound(null);
            return fluid;
        }
    }

    private ItemStack carry(int slot, int amount, int count) {
        var item = amount == 32000 ? quartz : amount > 1000 ? aluminium : ordinary;
        return carry(slot, item, amount, count);
    }

    private ItemStack carry(int slot, Cell item, int amount, int count) {
        var stack = new ItemStack(item, 1, item == aluminium ? 32407 : 0);
        if (amount > 0) assertEquals(amount, item.fill(stack, Cell.oxygen(amount), true));
        stack.stackSize = count;
        mc.thePlayer.inventory.setInventorySlotContents(slot, stack);
        return stack;
    }

    @BeforeEach void world() {
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        client = mockStatic(Minecraft.class);
        stations = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
        rules = mockStatic(StorageAccessConfig.class);
        gt = mockStatic(GtMachineInspector.class);
        adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(aluminium)).thenReturn("gregtech:gt.metaitem.01");
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(quartz)).thenReturn("ae2fc:certus_quartz_tank");
        // 无头环境没有 Forge 的水注册表。只为空石英罐用氧代替水做同样的单件装卸探测。
        adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call -> {
            ItemStack stack = call.getArgument(0);
            if (stack == null || stack.getItem() != quartz || quartz.getFluid(stack) != null)
                return call.callRealMethod();
            var probe = stack.copy();
            probe.stackSize = 1;
            return quartz.fill(probe, Cell.oxygen(quartzCapacity), true) == quartzCapacity
                    && quartz.drain(probe, quartzCapacity, true).amount == quartzCapacity;
        });
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(ordinary)).thenReturn("IC2:itemFluidCell");
        client.when(Minecraft::getMinecraft).thenReturn(mc);
        stations.when(StationRegistry::get).thenReturn(registry);
        rules.when(StorageAccessConfig::get).thenReturn(access);
        when(access.isPublicStationPermitted(any(), any())).thenReturn(true);
        when(access.canOperateDirectly(any())).thenReturn(true);
        when(registry.getStationsOfType(StationType.GT_MULTIBLOCK)).thenReturn(ALL);
        for (var station : ALL) {
            var p = station.pos;
            var tile = mock(TileEntity.class);
            when(mc.theWorld.blockExists(p.x, p.y, p.z)).thenReturn(true);
            when(mc.theWorld.getTileEntity(p.x, p.y, p.z)).thenReturn(tile);
            when(registry.getRecoveryStation(p)).thenReturn(station);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, p)).thenReturn(true);
        }
    }

    @AfterEach void close() {
        adapter.close();
        gt.close();
        rules.close();
        stations.close();
        client.close();
    }

    private void start(WorldStation station) {
        activity(station, true);
    }

    private void activity(WorldStation station, boolean running) {
        var p = station.pos;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        gt.when(() -> GtMachineInspector.isMachineActive(tile)).thenReturn(running);
        gt.when(() -> GtMachineInspector.observedActivity(tile, station.metaTileId)).thenReturn(running);
    }

    private ActiveMachineRun dispatch(RecipeStep recipe, int batches) {
        return dispatch(recipe, batches, Map.of());
    }

    private ActiveMachineRun dispatch(RecipeStep recipe, int batches, Map<ItemKey, Integer> reserved) {
        var plan = ProductionPlanner.plan(recipe.primaryOutput, recipe.primaryOutputCount * batches, true,
                Map.of(recipe.inputs.get(0).alternatives.get(0), batches, OXYGEN, recipe == STEEL ? 1000 * batches : 12000), List.of(A),
                item -> item.equals(recipe.primaryOutput) ? List.of(recipe) : List.of(), Map.of(), null);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        var stage = plan.stages.get(0);
        var reservations = new JobReservations(plan, new boolean[1], Map.of());
        reservations.queueStock(Map.of(), reserved);
        var dispatch = new MachineDispatch(plan, new boolean[1], Map.of(), () -> reservations);
        var registered = registry.getStationsOfType(StationType.GT_MULTIBLOCK);
        var assigned = dispatch.findMachine(stage, A.pos, mc.theWorld, registered, access);
        assertEquals(A, assigned);
        var run = new ActiveMachineRun(stage, assigned, 0);
        var beforeFetch = dispatch.planGroup(stage, assigned, A.pos);
        dispatch.assignParallelGroup(run, A.pos);
        assertEquals(beforeFetch == null ? null : beforeFetch.members,
                run.parallel == null ? null : run.parallel.members);
        run.sharedFluidDemandMb.put("oxygen", reserved.getOrDefault(OXYGEN, 0));
        dispatch.bindPorts(run, mc.theWorld, registered);
        return run;
    }

    @Test void anotherControllerCanStartBetweenOxygenPours(@TempDir Path dir) {
        var run = dispatch(ROAST, 4);
        assertFalse(StageMetrics.canShareBlastFeed(ROAST));
        assertNotNull(run.parallel);
        var batch = run.parallel;
        assertEquals(List.of(A, B), batch.members);
        assertEquals(A.inputBuses, batch.buses);
        assertEquals(List.of(RIGHT), batch.hatches);
        assertEquals(List.of(DRAIN), batch.outputs);
        assertEquals(List.of(OUT), batch.outputBuses);
        run.recordEmptyBeforeLoad(OUT);
        assertEquals(4, batch.limit(batch.buses.get(0), POWDER, 4));
        batch.accepted(batch.buses.get(0), POWDER, 4);
        run.loadedBusItems.put(batch.buses.get(0), Map.of(POWDER, 4));
        run.remainingItemsToLoad.put(POWDER, 0);
        assertEquals(0, batch.limit(batch.buses.get(0), POWDER, 4));
        assertEquals(12000, batch.portion(OXYGEN));
        assertEquals(4000, run.confirmFluidInput(RIGHT, OXYGEN, 4000, null));
        start(B);
        assertNull(run.activeExternalController(mc.theWorld));
        assertTrue(run.isWorkingInWorld(mc));
        run.loadedOnce = true;
        run.outputBoxesChecked = true;
        carry(9, 1000, 8);
        var visited = new java.util.ArrayList<BlockPos3>();
        try (var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) ->
                visited.add((BlockPos3) context.arguments().get(0)))) {
            var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc), action::getFailureReason);
            assertEquals(List.of(RIGHT), visited);
        }
        assertEquals(8000, batch.limit(RIGHT, OXYGEN, 12000));
        var runs = List.of(run);
        var snapshot = new JobRecoveryManager.RecoverySnapshot(GAS, 8000, 0, false,
                JobRecoveryManager.collectInFlightPositions(runs), 1).withFluidBalances(JobRecoveryManager.balances(runs));
        var file = dir.resolve("in-flight").toFile();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertEquals(List.of(A.pos, B.pos), restored.inFlightMachines);
        assertEquals(1, restored.fluidBalances.size());
        assertEquals(4000, restored.fluidBalances.get(0).poured());
        assertEquals(new JobRecoveryManager.BlastOutput(OUT, DRAIN, "sulfurdioxide", 2000, EXTRA, 1),
                restored.fluidBalances.get(0).blast());
        assertEquals(8000, run.confirmFluidInput(RIGHT, OXYGEN, 8000, null));
        assertEquals(0, run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(12000, run.getPouredInputFluidMb("oxygen"));
        assertEquals(8000, run.maximumOutput(run.primaryPerBatch()));
        assertEquals(Map.of(EXTRA, 4), run.expectedSolidByproducts());
        assertEquals(java.util.Set.of(OUT), run.externalOutputPorts);
        run.collectedOutput = 8000;
        assertTrue(run.mayClearRemainder(OUT, EXTRA, 4));
        assertFalse(run.mayClearRemainder(OUT, EXTRA, 5));
        var byproductOnly = JobRecoveryManager.balances(runs).get(0);
        assertEquals(0, byproductOnly.blast().remainingMb());
        assertFalse(byproductOnly.canReclaim(1000));
        run.creditCleanup(EXTRA, 4);
        assertFalse(run.mayClearRemainder(OUT, EXTRA, 1));
        assertTrue(JobRecoveryManager.balances(runs).isEmpty());
        start(C);
        assertEquals(C.pos, run.activeExternalController(mc.theWorld));
    }

    @Test @SuppressWarnings("unchecked")
    void idleSolidVisitRetainsItsMachineAndReceiptsWithNoCells() throws Exception {
        var recipe = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 20,
                List.of(IngredientSpec.consumed(DUST, 1)), List.of(), false, INGOT, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, A, 2, 2, Map.of(DUST, 2), List.of());
        var run = new ActiveMachineRun(stage, A, 0);
        run.loadedOnce = run.outputBoxesChecked = true;
        run.remainingItemsToLoad.clear();
        run.collectedOutput = 1;
        var job = new ProductionJob(ProductionPlan.ok(INGOT, 2, List.of(stage), Map.of(), Map.of(), null))
                .withScheduler(snapshot -> new com.gtnhrts.production.scheduling.DispatchIntent.WaitIdle(
                        1000, null, "busy", com.gtnhrts.production.scheduling.DecisionTrace.simple(-1, "WAIT")));
        var running = ProductionJob.class.getDeclaredField("runningStages");
        running.setAccessible(true);
        ((Map<Integer, ActiveMachineRun>) running.get(job)).put(0, run);
        var active = ProductionJob.class.getDeclaredField("activeStep");
        active.setAccessible(true);
        var idle = ProductionJob.class.getDeclaredField("idleFinishedRunningTicks");
        idle.setAccessible(true);
        var tick = ProductionJob.class.getDeclaredField("jobTick");
        tick.setAccessible(true);
        tick.setLong(job, 300);
        try (var loader = mockStatic(Loader.class);
             var lines = mockStatic(ProductionLineStore.class)) {
            lines.when(ProductionLineStore::get).thenReturn(mock(ProductionLineStore.class));
            run.lastVisitTick = 300;
            idle.setInt(job, 199);
            job.tick(mc);
            assertNull(active.get(job));
            assertEquals(ProductionJob.State.RUNNING, job.getState(), job::getFailureReason);
            run.lastVisitTick = 0;
            idle.setInt(job, 199);
            job.tick(mc);
            assertSame(run, assertInstanceOf(MultiblockProcessAction.class, active.get(job)).getRun());
            assertEquals(1, run.collectedOutput);
            assertFalse(run.hasRemainingInputsToLoad());
            assertFalse(TaskManager.StopAndRecoveryPolicy.shouldRecoverDrainCells(job, 0));
            assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanEmptyFluidCells("ZERO-PROGRESS COLLECT DEADLOCK", 0));
            assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanEmptyFluidCells("unable to drain; out of empty Fluid Cells", 0));
        }
    }

    @Test void oneBlastFurnaceStillLoadsEachInputOnce() {
        when(registry.getStationsOfType(StationType.GT_MULTIBLOCK)).thenReturn(List.of(A));
        var run = dispatch(ROAST, 2);
        assertNull(run.parallel);
        assertEquals(2, run.remainingItemsToLoad.get(POWDER));
        assertEquals(6000, run.confirmFluidInput(RIGHT, OXYGEN, 6000, null));
        assertEquals(0, run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(4000, run.maximumOutput(run.primaryPerBatch()));
        assertTrue(run.externalOutputPorts.isEmpty());
    }

    @Test void protectedPeerRemainsExternal() {
        when(access.isPublicStationPermitted(B, A.pos)).thenReturn(false);
        var run = dispatch(ROAST, 4);
        assertNull(run.parallel);
        start(B);
        assertEquals(B.pos, run.activeExternalController(mc.theWorld));
    }

    @Test void recoveryKeepsOnlyVerifiedOutstandingByproducts(@TempDir Path dir) {
        var run = dispatch(ROAST, 2);
        var runs = List.of(run);
        run.loadedBusItems.put(A.inputBuses.get(0), Map.of(POWDER, 2));
        run.remainingItemsToLoad.put(POWDER, 0);
        run.parallel.accepted(A.inputBuses.get(0), POWDER, 2);
        assertEquals(6000, run.confirmFluidInput(RIGHT, OXYGEN, 10716, null));
        assertNull(JobRecoveryManager.balances(runs).get(0).blast());
        run.recordEmptyBeforeLoad(OUT);
        var snapshot = new JobRecoveryManager.RecoverySnapshot(GAS, 4000, 0, false,
                JobRecoveryManager.collectInFlightPositions(runs), 1).withFluidBalances(JobRecoveryManager.balances(runs));
        var file = dir.resolve("blast").toFile();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var balance = JobRecoveryManager.readSnapshot(file).fluidBalances.get(0);
        assertEquals(4716, balance.due());
        var proof = balance.received(4716).blast();
        assertEquals(new JobRecoveryManager.BlastOutput(OUT, DRAIN, "sulfurdioxide", 4000, EXTRA, 2), proof);
        assertEquals(2000, proof.received(2000).remainingMb());
        assertNull(proof.received(4001));
        run.creditCleanup(EXTRA, 1);
        assertEquals(1, JobRecoveryManager.balances(runs).get(0).blast().count());
        start(C);
        assertEquals(C.pos, run.activeExternalController(mc.theWorld));
        assertNull(JobRecoveryManager.balances(runs).get(0).blast());
    }

    @Test void completedReturnKeepsBatchSizeAcrossRestartButLegacyBalanceCannotGuess(@TempDir Path dir) {
        var run = alreadySplit(32, 16, 16);
        run.initialHatchFluids.put(RIGHT, Map.of("oxygen", 0));
        run.confirmFluidInput(RIGHT, OXYGEN, 27716, null);
        run.confirmFluidInput(LEFT, OXYGEN, 16000, null);
        run.collectedOutput = 32;
        var runs = List.of(run);
        var snapshot = new JobRecoveryManager.RecoverySnapshot(INGOT, 32, 0, false,
                JobRecoveryManager.collectInFlightPositions(runs), 1).withFluidBalances(JobRecoveryManager.balances(runs));
        var file = dir.resolve("return").toFile();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var balance = JobRecoveryManager.readSnapshot(file).fluidBalances.get(0);
        assertEquals(11716, balance.due());
        assertEquals(9716, balance.afterConsumption(9716).due());
        assertSame(balance, balance.afterConsumption(10000));
        assertSame(balance, balance.afterConsumption(12716));
        var old = new JobRecoveryManager.FluidBalance(RIGHT, A.pos, A.metaTileId, "oxygen", 0, 27716, 11716);
        assertSame(old, old.afterConsumption(9716));
    }

    private ContainerSlotAdapter slots() {
        var open = new ContainerChest(mc.thePlayer.inventory, new InventoryBasic("hatch", false, 9));
        return ContainerSlotAdapter.inspect(open, null, null);
    }

    private ItemStack selected(ActiveMachineRun run, BlockPos3 hatch, int room) {
        var tank = new FluidSlotSyncHandler(new FluidTank(room)).canDrainSlot(true).canFillSlot(true);
        return selected(run, hatch, tank, Map.of());
    }

    private ItemStack selected(ActiveMachineRun run, BlockPos3 hatch, FluidSlotSyncHandler tank,
                               Map<ItemKey, Integer> reserved) {
        int need = run.parallel.limit(hatch, OXYGEN, run.remainingFluidsToLoad.get(OXYGEN));
        var chosen = MultiblockProcessAction.selectHatchCell(run, slots(), OXYGEN, need, reserved, tank, false);
        return chosen == null ? null : chosen.slot.getStack();
    }

    @ParameterizedTest @CsvSource({"10716,716", "10000,0", "8300,0"})
    void oneAluminiumCellMustNotSplitThePowderBeforeTheFirstClick(int actual, int due) {
        var cell = carry(9, 10716, 1);
        carry(10, 0, 9);
        var run = dispatch(STEEL, 10);
        assertNotNull(run.parallel);
        assertEquals(List.of(A, B), run.parallel.members);
        assertEquals(10000, run.parallel.portion(OXYGEN));
        assertEquals(10, run.parallel.limit(A.inputBuses.get(0), DUST, 10));
        assertEquals(0, run.parallel.limit(C.inputBuses.get(0), DUST, 10));
        assertSame(cell, selected(run, RIGHT, 32000));
        assertEquals(Math.min(actual, 10000), run.confirmFluidInput(RIGHT, OXYGEN, actual, null));
        assertEquals(Math.max(0, 10000 - actual), run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(actual, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
        assertEquals(due, run.hatchReturns.at(RIGHT).getOrDefault("oxygen", 0));
        assertEquals(0, run.parallel.reassignToFedFurnaces(LEFT, OXYGEN, 4000));
    }

    @ParameterizedTest @CsvSource({"6000,1,4000,1", "1000,6,4000,1", "1000,6,1000,4", "3000,2,4000,1"})
    void independentlySuppliedFurnacesKeepBothBuses(int first, int n, int second, int m) {
        carry(9, first, n);
        carry(10, second, m);
        var run = dispatch(STEEL, 10);
        assertEquals(ALL, run.parallel.members);
        assertEquals(6, run.parallel.limit(A.inputBuses.get(0), DUST, 10));
        assertEquals(4, run.parallel.limit(C.inputBuses.get(0), DUST, 10));
        assertEquals(6000, run.parallel.limit(RIGHT, OXYGEN, 10000));
        assertEquals(4000, run.parallel.limit(LEFT, OXYGEN, 10000));
        assertEquals(first, ItemKeyAdapter.getContainedFluid(selected(run, RIGHT, 32000)).amount);
        assertEquals(second, ItemKeyAdapter.getContainedFluid(selected(run, LEFT, 32000)).amount);
    }

    @Test void threeLargeTanksAreNotThreeFreeTanks() {
        carry(9, 10716, 1);
        var full = carry(10, 32000, 3);
        int later = 23000 + 2331 + 4000 + 32000 + 22000;
        var run = dispatch(STEEL, 31, Map.of(OXYGEN, later));
        assertEquals(List.of(A, B), run.parallel.members);
        assertEquals(31, run.parallel.limit(A.inputBuses.get(0), DUST, 31));
        assertEquals(31000, run.parallel.portion(OXYGEN));
        assertSame(full, selected(run, RIGHT, 32000));
        assertEquals(31000, run.confirmFluidInput(RIGHT, OXYGEN, 32000, null));
        assertEquals(1000, run.hatchReturns.at(RIGHT).get("oxygen"));
        assertEquals(83331, run.sharedFluidDemandMb.get("oxygen"));
    }

    @ParameterizedTest @CsvSource({"5000,5000", "7000,3000"})
    void beforeTheFirstClickDustFollowsDivisibleOxygen(int first, int second) {
        carry(9, first, 1);
        carry(10, second, 1);
        var run = dispatch(STEEL, 10);
        assertEquals(ALL, run.parallel.members);
        assertEquals(first / 1000, run.parallel.limit(A.inputBuses.get(0), DUST, 10));
        assertEquals(second / 1000, run.parallel.limit(C.inputBuses.get(0), DUST, 10));
        assertEquals(first, run.parallel.limit(RIGHT, OXYGEN, 10000));
        assertEquals(second, run.parallel.limit(LEFT, OXYGEN, 10000));
        assertEquals(first, ItemKeyAdapter.getContainedFluid(selected(run, RIGHT, 32000)).amount);
        assertEquals(second, ItemKeyAdapter.getContainedFluid(selected(run, LEFT, 32000)).amount);
    }

    @Test void reservedFullCellCannotJustifyASplit() {
        carry(9, 6000, 1);
        var four = carry(10, 1000, 4);
        var run = dispatch(STEEL, 10, Map.of(ItemKeyAdapter.fromStack(four), 4));
        assertEquals(List.of(A, B), run.parallel.members);
    }

    @Test void theSameFourThousandLitresCannotBeAllocatedTwice() {
        carry(9, 4000, 1);
        carry(10, 2000, 1);
        carry(11, 10000, 1);
        var run = dispatch(STEEL, 10, Map.of(OXYGEN, 6000));
        assertEquals(List.of(A, B), run.parallel.members);
    }

    private com.cleanroommc.modularui.screen.ModularContainer manualWindow(BlockPos3 pos) {
        var tile = port(pos);
        tile.xCoord = pos.x;
        tile.yCoord = pos.y;
        tile.zCoord = pos.z;
        var data = mock(com.cleanroommc.modularui.factory.PosGuiData.class);
        when(data.getTileEntity()).thenReturn(tile);
        var window = mock(com.cleanroommc.modularui.screen.ModularContainer.class);
        when(window.getGuiData()).thenReturn(data);
        mc.thePlayer.openContainer = window;
        return window;
    }

    @Test @SuppressWarnings("unchecked")
    void pausedSplitPourCreditsOnlyTheHatchThenCollectsOnlyFedBatches() throws Exception {
        var run = alreadySplit(32, 16, 16);
        var job = new ProductionJob(ProductionPlan.ok(INGOT, 32, List.of(run.stage), Map.of(), Map.of(), null));
        var running = ProductionJob.class.getDeclaredField("runningStages");
        running.setAccessible(true);
        ((Map<Integer, ActiveMachineRun>) running.get(job)).put(0, run);
        run.outputBoxesChecked = true;
        run.initialHatchFluids.put(RIGHT, new java.util.LinkedHashMap<>(Map.of("oxygen", 0)));
        job.pauseByUser(mc);
        var slots = ContainerSlotAdapter.inspect(null, null, null);
        var out = new InventoryBasic("Output", false, 1);
        slots.machineOutputSlots.add(new net.minecraft.inventory.Slot(out, 0, 0, 0));
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        when(access.portAccess(any(), any())).thenReturn(StorageAccessConfig.Access.ALLOWED);
        gt.when(() -> GtMachineInspector.liveFluidHatch(eq(mc.theWorld), any(), any(), eq(true))).thenReturn(true);
        gt.when(() -> GtMachineInspector.liveItemBus(eq(mc.theWorld), any(), any(), eq(false))).thenReturn(true);
        var tank = new FluidSlotSyncHandler(new FluidTank(32000)).canFillSlot(true);
        var carried = carry(10, quartz, 16000, 1);
        try (var windows = mockStatic(HeadlessContainerHelper.class);
             var containers = mockStatic(ContainerSlotAdapter.class);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            windows.when(() -> HeadlessContainerHelper.isPlayerOwnedWindow(mc)).thenReturn(true);
            containers.when(() -> ContainerSlotAdapter.inspect(any(), isNull(), any())).thenReturn(slots);
            manualWindow(OUT);
            out.setInventorySlotContents(0, new ItemStack(metal, 2, 11306));
            assertFalse(job.observeManualOutput(mc));
            run.confirmFluidInput(RIGHT, OXYGEN, 11716, null);
            assertEquals(4284, run.parallel.limit(RIGHT, OXYGEN, 32000));
            var window = manualWindow(RIGHT);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            setLevel(tank, 5716);
            assertFalse(job.observeManualOutput(mc));
            assertEquals(16000, quartz.drain(carried, 16000, true).amount);
            assertFalse(job.observeManualOutput(mc));
            setLevel(tank, 21716);
            assertTrue(job.observeManualOutput(mc));
            assertFalse(job.observeManualOutput(mc));
            assertEquals(27716, run.getPouredInputFluidMb("oxygen"));
            assertEquals(27716, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
            assertEquals(11716, run.hatchReturns.at(RIGHT).get("oxygen"));
            assertEquals(0, run.parallel.limit(RIGHT, OXYGEN, 32000));
            assertEquals(16000, run.parallel.limit(LEFT, OXYGEN, 32000));
            assertFalse(run.manualInput(RIGHT, OXYGEN, 1, 21717));
            assertFalse(run.loadedOnce);
            assertEquals(16, run.fullyFedBatches());
            var bus = manualWindow(OUT);
            assertFalse(job.observeManualOutput(mc));
            var old = out.decrStackSize(0, 2);
            mc.thePlayer.inventory.setInventorySlotContents(11, old);
            assertFalse(job.observeManualOutput(mc));
            assertEquals(0, run.collectedOutput);
            out.setInventorySlotContents(0, new ItemStack(metal, 18, 11306));
            assertFalse(job.observeManualOutput(mc));
            out.decrStackSize(0, 18);
            old.stackSize += 18;
            assertFalse(job.observeManualOutput(mc));
            out.setInventorySlotContents(0, new ItemStack(metal, 16, 11306));
            assertFalse(job.observeManualOutput(mc));
            out.decrStackSize(0, 6);
            old.stackSize += 6;
            assertTrue(job.observeManualOutput(mc));
            assertFalse(job.observeManualOutput(mc));
            assertEquals(6, run.collectedOutput);
            verify(window, never()).slotClick(anyInt(), anyInt(), anyInt(), any());
            verify(bus, never()).slotClick(anyInt(), anyInt(), anyInt(), any());
        }
        job.resumeFromPause();
        assertEquals(Map.of(OXYGEN, 16000), run.getRemainingTopUpDeficits());
        assertEquals(6, job.hud(0, 32, System.currentTimeMillis()).received());
        mc.thePlayer.openContainer = null;
        var output = port(OUT);
        output.setInventorySlotContents(0, out.getStackInSlot(0));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        setLevel(tank, 11716);
        carry(10, quartz, 16000, 1);
        withBlastWindows(run, output, tank, left, () -> {
            visit(run, 500);
            assertEquals(16, run.collectedOutput);
            assertEquals(List.of(16000), pours);
            assertEquals(16000, run.pouredHatchFluids.get(LEFT).get("oxygen"));
            assertEquals(27716, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
            assertFalse(run.hasRemainingInputsToLoad());
            assertTrue(run.loadedOnce);
            setLevel(left, 0);
            output.setInventorySlotContents(0, new ItemStack(metal, 16, 11306));
            visit(run, 3000);
            assertEquals(32, run.collectedOutput);
            assertFalse(run.hasFluidReturns());
            assertTrue(run.canReleaseStation());
            assertEquals(11716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
        });
    }

    @Test void sharedSolidBusKeepsExcessInOneReturnLedger() {
        var peer = WorldStation.gtMultiblock(C.pos, MAP, "EBF", 3, 1000, 2801, false,
                List.of(), A.inputBuses, List.of(OUT), List.of(LEFT), List.of());
        var stage = new ProductionPlan.PlannedStage(0, STEEL, A, 32, 32,
                Map.of(DUST, 32, OXYGEN, 32000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.parallel = new MultiblockBatch(stage, List.of(A, peer));
        assertTrue(run.parallel.canShareFeed(OXYGEN));
        run.confirmFluidInput(RIGHT, OXYGEN, 11716, null);
        assertTrue(run.manualInput(RIGHT, OXYGEN, 16000, 27716));
        assertEquals(16000, run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(16000, run.parallel.limit(LEFT, OXYGEN, 32000));
        assertEquals(11716, run.parallel.sharedReturnMb());
        assertFalse(run.hatchReturns.pending());
        assertEquals(16000, run.confirmFluidInput(LEFT, OXYGEN, 16000, null));
        assertEquals(43716, run.getPouredInputFluidMb("oxygen"));
        assertEquals(11716, run.parallel.sharedReturnMb());
    }

    @Test void excessManualSolidsLeaveTheOtherBusQuotaIntact() {
        var stage = new ProductionPlan.PlannedStage(0, STEEL, A, 32, 32,
                Map.of(DUST, 32, OXYGEN, 32000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.parallel = new MultiblockBatch(stage, ALL);
        var bus = A.inputBuses.get(0);
        assertTrue(run.manualInput(bus, DUST, 24, 24));
        assertEquals(24, run.loadedBusItems.get(bus).get(DUST));
        assertEquals(16, run.remainingItemsToLoad.get(DUST));
        assertEquals(16, run.parallel.limit(C.inputBuses.get(0), DUST, 32));
        assertFalse(run.manualInput(bus, DUST, 1, 25));
    }

    private ActiveMachineRun alreadySplit(int batches, int first, int second) {
        // 旧订单的四个控制器都已归本批，不能沿用新单集中派工时登记的外部控制器。
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, STEEL, A, batches, batches,
                Map.of(DUST, batches, OXYGEN, 1000 * batches), List.of()), 0);
        run.parallel = new MultiblockBatch(run.stage, ALL);
        run.parallel.accepted(C.inputBuses.get(0), DUST, second);
        run.parallel.accepted(A.inputBuses.get(0), DUST, first);
        run.remainingItemsToLoad.put(DUST, 0);
        assertEquals(0, run.parallel.limit(A.inputBuses.get(0), DUST, batches));
        assertEquals(0, run.parallel.limit(C.inputBuses.get(0), DUST, batches));
        return run;
    }

    @Test void mixedQuartzTanksAndStackedCellsUseOnlyTheAvailableUnits() {
        var bag = ProductionInventory.slots(mc.thePlayer.inventory.mainInventory);
        var random = new java.util.Random(144);
        for (int slot = 0; slot < 33; slot++) carry(slot, quartz, 1050 + 2 * random.nextInt(4750), 1);
        carry(33, 1000, 64);
        var plan = MultiblockBatch.nextPour(bag, Map.of(), OXYGEN, 63999, 63999, 52457);
        int amount = 0;
        for (var p = plan; p != null; p = p.previous()) {
            assertTrue(p.count() <= (p.unit() == 1000 ? 64 : 1));
            amount += p.unit() * p.count();
        }
        assertEquals(64000, amount);
        carry(34, quartz, 16000, 1);
        carry(35, quartz, 4284, 1);
        assertEquals(new MultiblockBatch.Pour(4284, 1, null),
                MultiblockBatch.nextPour(bag, Map.of(), OXYGEN, 4284, 16000, 52457));
        assertEquals(new MultiblockBatch.Pour(16000, 1, null),
                MultiblockBatch.nextPour(bag, Map.of(), OXYGEN, 16000, 4284, 52457));
    }

    @Test void aSingleExactTankCannotProveBothQuotas() {
        var exact = carry(9, quartz, 16000, 1);
        var large = carry(10, quartz, 32000, 1);
        assertNull(MultiblockBatch.nextPour(List.of(exact, large), Map.of(), OXYGEN, 16000, 16000, 16000));
    }

    // 用有真实库存槽的方块承载模拟的 GT 端口，让窗口归属和每次点击都走正式校验。
    private TileEntityChest port(BlockPos3 pos) {
        var machine = mock(IMetaTileEntity.class);
        var tile = mock(TileEntityChest.class, withSettings().useConstructor()
                .extraInterfaces(IGregTechTileEntity.class).defaultAnswer(call ->
                        call.getMethod().getName().equals("getMetaTileEntity") ? machine : CALLS_REAL_METHODS.answer(call)));
        doNothing().when(tile).openInventory();
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        return tile;
    }

    private void visit(ActiveMachineRun run, long tick) {
        visits.clear();
        var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
        finish(action);
        assertFalse(action.hasPendingTransfer());
        run.finishVisit(tick);
    }

    private void finish(IExecutionStep action) {
        var status = IExecutionStep.Status.RUNNING;
        var receipts = ClickReceipts.live();
        for (int i = 0; i < 180 && status == IExecutionStep.Status.RUNNING; i++) {
            status = action.tick(mc);
            if (sync != null && --delay == 0) {
                sync.run();
                sync = null;
            }
            if (receipts.unsettled()) {
                var open = mc.thePlayer.openContainer;
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(mc.getNetHandler(), open, open.windowId));
                receipts.reset();
            }
        }
        assertEquals(IExecutionStep.Status.DONE, status, () -> visits + " " + action.getFailureReason());
        assertNull(mc.thePlayer.inventory.getItemStack());
    }

    private void assertSupply(ActiveMachineRun run, int missing) {
        var inventory = registry.collectPlayerInventoryStock(mc.thePlayer);
        var supplies = new StageSupplies(mock(JobReservations.class));
        assertEquals(missing == 0 ? Map.of() : Map.of(OXYGEN, missing), supplies.forCollection(mc, run, inventory));
    }

    private static void setLevel(FluidSlotSyncHandler tank, int amount) {
        var fluid = amount > 0 ? Cell.oxygen(amount) : null;
        ((FluidTank) tank.getFluidTank()).setFluid(fluid);
        tank.setValue(fluid, false, false);
    }

    private void withBlastWindows(ActiveMachineRun run, TileEntityChest output, FluidSlotSyncHandler right,
                                  FluidSlotSyncHandler left, Runnable test) {
        var player = mc.thePlayer;
        var bag = player.inventory;
        port(RIGHT);
        port(LEFT);
        for (var member : run.parallel.members) {
            var tile = port(member.pos);
            gt.when(() -> GtMachineInspector.inspectTileEntity(mc.theWorld, tile, member.pos)).thenReturn(member);
        }
        gt.when(() -> GtMachineInspector.liveFluidHatch(eq(mc.theWorld), any(), any(), eq(true))).thenReturn(true);
        gt.when(() -> GtMachineInspector.liveItemBus(eq(mc.theWorld), any(), any(), anyBoolean())).thenReturn(true);
        gt.when(() -> GtMachineInspector.inspectSlotLayout(any())).thenAnswer(call -> call.getArgument(0) == output
                ? new GtMachineInspector.SlotLayout(0, 0, 0, 1, -1, -1)
                : new GtMachineInspector.SlotLayout(0, 1, 0, 0, 1, -1));
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        var receipts = ClickReceipts.live();
        receipts.reset();
        ClickReceipts.enterDispatch();
        try (var loader = mockStatic(Loader.class);
             var circuits = mockStatic(GtCircuitHelper.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
                 var pos = (BlockPos3) context.arguments().get(0);
                 visits.add(pos);
                 when(walk.tick(mc)).thenAnswer(call -> {
                     var inv = (TileEntityChest) mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                     player.openContainer = new ContainerChest(bag, inv);
                     player.openContainer.windowId = windowNumber++ % 100 + 1;
                     if (onOpen != null) {
                         onOpen.run();
                         onOpen = null;
                     }
                     return IExecutionStep.Status.DONE;
                 });
             })) {
            circuits.when(() -> GtCircuitHelper.hasGhostCircuit(any(), any())).thenReturn(true);
            circuits.when(() -> GtCircuitHelper.readCurrentCircuit(any(), any(), any())).thenReturn(11);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenCallRealMethod();
            windows.when(() -> HeadlessContainerHelper.isServerContainerOpen(mc)).thenCallRealMethod();
            windows.when(() -> HeadlessContainerHelper.readyForResupply(mc)).thenReturn(true);
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(call -> {
                player.openContainer = null;
                return null;
            });
            when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
                int window = call.getArgument(0), index = call.getArgument(1);
                int button = call.getArgument(2), mode = call.getArgument(3);
                assertEquals(player.openContainer.windowId, window);
                var result = player.openContainer.slotClick(index, button, mode, player);
                if (beforeClick != null && bag.getItemStack() != null && bag.getItemStack().getItem() == quartz) {
                    beforeClick.run();
                    beforeClick = null;
                }
                receipts.sent(link, window, index, button, mode, ++transaction);
                receipts.confirmed(link, window, transaction, true);
                return result;
            });
            gui.when(() -> FluidGuiHelper.findFluidHandlers(any())).thenAnswer(call -> {
                var pos = visits.get(visits.size() - 1);
                if (pos.equals(STORE)) return List.of(storage);
                return pos.equals(RIGHT) ? List.of(right) : pos.equals(LEFT) ? List.of(left) : List.of();
            });
            gui.when(() -> FluidGuiHelper.clickFluidSlot(any(), anyBoolean())).thenAnswer(call -> {
                var tank = call.getArgument(0, FluidSlotSyncHandler.class);
                var held = bag.getItemStack();
                var item = (Cell) held.getItem();
                if (held.stackSize > 1) assertFalse(call.getArgument(1, Boolean.class));
                var one = held.copy();
                one.stackSize = 1;
                var backing = (FluidTank) tank.getFluidTank();
                int prior = backing.getFluidAmount();
                // MUI2 双向槽未满时先倒，仓满或光标罐已空才会抽。
                if (item.getFluid(one) != null && backing.getFluidAmount() < backing.getCapacity()) {
                    assertTrue(tank.canFillSlot());
                    if (run.isComplete()) assertNotNull(afterDeposit);
                    var moved = item.drain(one, backing.getCapacity() - backing.getFluidAmount(), true);
                    pours.add(moved.amount);
                    setLevel(tank, backing.getFluidAmount() + moved.amount);
                    if (run.isComplete()) afterDeposit.run();
                } else {
                    assertTrue(tank.canDrainSlot());
                    assertNotNull(tank.getValue());
                    if (onDrain != null) onDrain.run();
                    if (tank.getValue() == null) return true;
                    int moved = item.fill(one, tank.getValue(), true);
                    assertTrue(moved > 0);
                    refunds.add(new Refund(tank == right ? RIGHT : LEFT, moved));
                    setLevel(tank, backing.getFluidAmount() - moved);
                    if (afterDrain != null) afterDrain.run();
                }
                if (held.stackSize == 1) bag.setItemStack(one);
                else {
                    held.stackSize--;
                    assertTrue(bag.addItemStackToInventory(one));
                }
                if (delayed != null && run.isComplete()) {
                    assertNull(sync, "上一拍仍有未同步的回执");
                    delay = 5;
                    if (delayed.equals("level")) {
                        int actual = backing.getFluidAmount();
                        setLevel(tank, prior);
                        sync = () -> setLevel(tank, actual);
                    } else {
                        bag.setItemStack(held);
                        sync = () -> bag.setItemStack(one);
                    }
                }
                return true;
            });
            test.run();
        } finally {
            ClickReceipts.leaveDispatch();
            receipts.reset();
        }
    }

    private void occupySlots(int count) {
        var filler = new Item();
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(filler)).thenReturn("test:filler");
        var bag = mc.thePlayer.inventory;
        int used = 0;
        for (var item : bag.mainInventory) if (item != null) used++;
        for (int i = 0; i < bag.mainInventory.length && used < count; i++) {
            if (bag.getStackInSlot(i) != null) continue;
            bag.setInventorySlotContents(i, new ItemStack(filler, 64));
            used++;
        }
        assertEquals(count, used);
    }

    @ParameterizedTest @CsvSource({"true,4284,32000,0", "false,4284,32000,0", "true,32000,32000,0",
            "true,16000,32000,11716", "false,16000,32000,11716",
            "true,32000,32000,27000", "false,32000,64000,27716"})
    void splitTopUpUsesTheOnlyMatchingTankThenFetchesTheBalance(boolean nearRight, int refill, int capacity, int refund) {
        if (refill == 16000) quartzCapacity = 16000;
        var stage = new ProductionPlan.PlannedStage(8, STEEL, B, 32, 32,
                Map.of(DUST, 32, OXYGEN, 32000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.parallel = new MultiblockBatch(stage, List.of(B, A, D, C));
        assertTrue(run.parallel.independentBlastFeeds);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.sharedFluidDemandMb.put("oxygen", 22000 + 24000 + 2457 + 4000);
        var player = mc.thePlayer;
        var bag = player.inventory;
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        when(registry.collectPlayerInventoryStock(player)).thenCallRealMethod();
        bag.setInventorySlotContents(14, new ItemStack(metal, 32, 2306));
        bag.setInventorySlotContents(10, new ItemStack(metal, 31, 11306));
        carry(9, quartz, 11716, 1);
        carry(12, 0, 8);
        player.posX = RIGHT.x;
        player.posY = RIGHT.y;
        player.posZ = RIGHT.z;
        var output = port(OUT);
        var rightBus = port(B.inputBuses.get(0));
        var leftBus = port(D.inputBuses.get(0));
        var right = new FluidSlotSyncHandler(new FluidTank(capacity)).canFillSlot(true).canDrainSlot(true);
        var left = new FluidSlotSyncHandler(new FluidTank(32000)).canFillSlot(true).canDrainSlot(true);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 5400);
            assertEquals(16, rightBus.getStackInSlot(0).stackSize);
            assertEquals(16, leftBus.getStackInSlot(0).stackSize);
            assertEquals(0, run.remainingItemsToLoad.get(DUST));
            assertEquals(11716, run.getPouredInputFluidMb("oxygen"));
            start(A);
            start(B);
            rightBus.decrStackSize(0, 6);
            setLevel(right, 5716);
            output.setInventorySlotContents(0, new ItemStack(metal, 6, 11306));
            visit(run, 5576);
            assertEquals(6, run.collectedOutput);
            assertEquals(37, ProductionInventory.countSolidIncludingCursor(mc, INGOT));
            assertSupply(run, 20284);

            carry(31, quartz, 16000, 1);
            occupySlots(33);
            assertSame(bag.getStackInSlot(31), selected(run, RIGHT, 32000));
            assertSupply(run, 4284);
            player.posX = nearRight ? RIGHT.x : LEFT.x;
            visit(run, 6359);
            assertEquals(List.of(11716, 16000), pours);
            assertEquals(16000, left.getFluidTank().getFluidAmount());
            assertEquals(4284, run.remainingFluidsToLoad.get(OXYGEN));
            assertEquals(4284, run.parallel.limit(RIGHT, OXYGEN, 32000));
            assertEquals(0, run.parallel.limit(LEFT, OXYGEN, 32000));
            assertEquals(6, run.collectedOutput);
            assertSupply(run, 4284);
            assertEquals(List.of(LEFT, OUT), visits);
            assertFalse(run.lastFluidLoadStoppedByTankFull);
            assertFalse(run.isReadyForVisit(mc, 6368));
            assertTrue(run.isReadyForVisit(mc, 6369));

            player.posX = LEFT.x;
            var empty = bag.getStackInSlot(31);
            assertTrue(ItemKeyAdapter.isEmptyFluidContainer(empty));
            assertEquals(refill, quartz.fill(empty, Cell.oxygen(refill), true));
            if (refund > 0) {
                // 右侧再用掉 5 批，仓内为本次实投的 716 L，开单前为零。
                rightBus.decrStackSize(0, 5);
                setLevel(right, 716);
            } else if (refill == 32000) {
                setLevel(right, 32000);
                visit(run, 6400);
                assertEquals(List.of(RIGHT, OUT), visits);
                assertEquals(List.of(11716, 16000), pours);
                assertTrue(run.lastFluidLoadStoppedByTankFull);
                assertFalse(run.isReadyForVisit(mc, 6410));
                assertTrue(run.isReadyForVisit(mc, 6700));
                setLevel(right, 32000 - 4284);
            }
            assertSupply(run, 0);
            visit(run, refill == 32000 ? 6700 : 6400);
            assertEquals(List.of(RIGHT, OUT), visits);
            assertFalse(run.lastFluidLoadStoppedByTankFull);
            assertEquals(List.of(11716, 16000, 4284 + refund), pours);
            assertEquals(16000 + refund, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
            assertEquals(16000, run.pouredHatchFluids.get(LEFT).get("oxygen"));
            assertFalse(run.hasRemainingInputsToLoad());
            assertEquals(refund, run.hatchReturns.at(RIGHT).getOrDefault("oxygen", 0));
            assertTrue(refunds.isEmpty());
            assertEquals(refill - 4284 - refund, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertEquals(52457, run.sharedFluidDemandMb.get("oxygen"));
            int remaining = refund > 0 ? 5 : 10;
            rightBus.decrStackSize(0, remaining);
            leftBus.decrStackSize(0, 16);
            setLevel(right, right.getFluidTank().getFluidAmount() - remaining * 1000);
            setLevel(left, 0);
            output.setInventorySlotContents(0, new ItemStack(metal, 26, 11306));
            ALL.forEach(member -> activity(member, false));
            int carried = refund > 0 ? refill - 4284 - refund : 0;
            if (carried > 0) afterDeposit = () ->
                    assertEquals(refund + carried, right.getFluidTank().getFluidAmount());
            visit(run, 9000);
            assertEquals(refund > 0 ? List.of(OUT, RIGHT) : List.of(OUT), visits);
            assertEquals(refund > 0 ? List.of(new Refund(RIGHT, refund + carried)) : List.of(), refunds);
            if (carried > 0) assertEquals(List.of(11716, 16000, 4284 + refund, carried), pours);
            assertEquals(32000, run.getPouredInputFluidMb("oxygen") - refund);
            assertEquals(refill - 4284, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
            assertEquals(32, run.collectedOutput);
            assertTrue(run.isComplete());
            assertEquals(63, ProductionInventory.countSolidIncludingCursor(mc, INGOT));
        });
    }

    @ParameterizedTest @CsvSource({"32000,16000", "16000,10284", "10000,4284"})
    void alreadyAtSmallHatchPoursThenReusesItsOnlyTank(int capacity, int first) {
        quartzCapacity = 16000;
        var run = alreadySplit(32, 16, 16);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.initialHatchFluids.put(RIGHT, new java.util.LinkedHashMap<>(Map.of("oxygen", 0)));
        run.confirmFluidInput(RIGHT, OXYGEN, 11716, null);
        run.collectedOutput = 6;
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var bag = mc.thePlayer.inventory;
        bag.setInventorySlotContents(12, new ItemStack(metal, 37, 11306));
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(capacity));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        setLevel(right, 5716);
        mc.thePlayer.posX = RIGHT.x;
        carry(10, quartz, 4284, 1);
        onOpen = () -> carry(10, quartz, 16000, 1);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 200);
            assertEquals(RIGHT, visits.get(0));
            assertEquals(first, pours.get(0));
            assertEquals(0, run.parallel.limit(RIGHT, OXYGEN, 32000));
            assertEquals(first - 4284, run.hatchReturns.at(RIGHT).getOrDefault("oxygen", 0));
            assertEquals(first, run.parallel.limit(LEFT, OXYGEN, 32000));
            assertEquals(first, run.remainingFluidsToLoad.get(OXYGEN));
            assertFalse(run.lastFluidLoadStoppedByTankFull);
            assertEquals(6, run.collectedOutput);
            assertEquals(16000, quartz.fill(bag.getStackInSlot(10), Cell.oxygen(16000), true));
            visit(run, 500);
            assertFalse(run.hasRemainingInputsToLoad());
            assertEquals(0, run.remainingItemsToLoad.get(DUST));
            assertEquals(11716 + first, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
            assertEquals(32000 - first, run.pouredHatchFluids.get(LEFT).get("oxygen"));
            setLevel(right, first - 4284);
            setLevel(left, 16000 - first);
            output.setInventorySlotContents(0, new ItemStack(metal, 26, 11306));
            if (first > 4284 && first < 16000) afterDeposit = () -> {};
            visit(run, 3000);
            assertEquals(11716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
            assertEquals(63, ProductionInventory.countSolidIncludingCursor(mc, INGOT));
        });
    }

    @Test @SuppressWarnings("unchecked")
    void dispatcherUsesTheCarriedWaveThenSelectsTheSameEmptyTankForAnOversizedRefill() throws Exception {
        quartzCapacity = 16000;
        var run = alreadySplit(32, 16, 16);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.confirmFluidInput(RIGHT, OXYGEN, 11716, null);
        var job = new ProductionJob(ProductionPlan.ok(INGOT, 32, List.of(run.stage), Map.of(), Map.of(), null));
        var running = ProductionJob.class.getDeclaredField("runningStages");
        running.setAccessible(true);
        ((Map<Integer, ActiveMachineRun>) running.get(job)).put(0, run);
        var dispatch = ProductionJob.class.getDeclaredMethod("executeReadyCollect", Minecraft.class, ActiveMachineRun.class);
        dispatch.setAccessible(true);
        var active = ProductionJob.class.getDeclaredField("activeStep");
        active.setAccessible(true);
        var store = OUT.offset(15, 0, 0);
        when(registry.collectPlayerInventoryStock(mc.thePlayer)).thenCallRealMethod();
        when(registry.getFetchSnapshot(any())).thenReturn(Map.of(store, Map.of(OXYGEN, 32000)));
        var only = carry(10, quartz, 16000, 1);
        try (var loader = mockStatic(Loader.class);
             var lines = mockStatic(ProductionLineStore.class)) {
            lines.when(ProductionLineStore::get).thenReturn(mock(ProductionLineStore.class));
            dispatch.invoke(job, mc, run);
            assertInstanceOf(MultiblockProcessAction.class, active.get(job));
            assertEquals(16000, quartz.drain(only, 16000, true).amount);
            run.confirmFluidInput(LEFT, OXYGEN, 16000, null);
            dispatch.invoke(job, mc, run);
            var fetch = assertInstanceOf(StorageFetchAction.class, active.get(job));
            assertEquals(store, fetch.getChestPos());
            var choose = StorageFetchAction.class.getDeclaredMethod("findEmptyFluidContainerGuiSlot",
                    Minecraft.class, ContainerSlotAdapter.class, FluidStack.class, int.class,
                    FluidSlotSyncHandler.class, TileEntity.class);
            choose.setAccessible(true);
            var selected = (net.minecraft.inventory.Slot) choose.invoke(fetch, mc, slots(), Cell.oxygen(16000),
                    4284, null, null);
            assertNotNull(selected);
            assertSame(only, selected.getStack());
        }
    }

    private IExecutionStep resumeReturn(ProductionJob job, ActiveMachineRun run) {
        return assertDoesNotThrow(() -> {
            var resume = ProductionJob.class.getDeclaredMethod("continueDrainSupply", Minecraft.class, ActiveMachineRun.class);
            resume.setAccessible(true);
            resume.invoke(job, mc, run);
            var active = ProductionJob.class.getDeclaredField("activeStep");
            active.setAccessible(true);
            return (IExecutionStep) active.get(job);
        });
    }

    @ParameterizedTest @CsvSource({"true,false", "false,true", "false,false"})
    void onlyConfirmedMissingDrainCarrierRequestsCells(boolean carried, boolean planned) {
        var recipe = new RecipeStep("oxygen", RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 20,
                List.of(IngredientSpec.consumed(DUST, 1)), List.of(), false, OXYGEN, 576, List.of());
        var stage = new ProductionPlan.PlannedStage(planned ? 1 : 0, recipe, A, 1, 576, Map.of(DUST, 1), List.of());
        var run = new ActiveMachineRun(stage, A, 0);
        run.loadedOnce = true;
        run.remainingItemsToLoad.clear();
        run.drainSupply.request(DRAIN, Cell.oxygen(576), false, 576);
        var boot = new ProductionPlan.PlannedStage(0, STEEL, B, 1, 1, Map.of(DUST, 1), List.of());
        var job = new ProductionJob(ProductionPlan.ok(OXYGEN, 576, planned ? List.of(boot, stage) : List.of(stage),
                Map.of(), Map.of(), null, planned ? 0 : -1));
        if (carried) carry(10, quartz, 0, 1);
        var key = ItemKey.of("IC2:itemFluidCell", 0);
        adapter.when(ItemKeyAdapter::getUniversalFluidCellKey).thenReturn(key);
        adapter.when(() -> ItemKeyAdapter.toStack(key)).thenReturn(new ItemStack(ordinary));
        try (var loader = mockStatic(Loader.class);
             var windows = mockStatic(HeadlessContainerHelper.class)) {
            windows.when(() -> HeadlessContainerHelper.readyForResupply(mc)).thenReturn(true);
            var step = resumeReturn(job, run);
            if (carried) assertSame(run, assertInstanceOf(MultiblockProcessAction.class, step).getRun());
            else assertNull(step);
            assertEquals(!carried && !planned, TaskManager.StopAndRecoveryPolicy.shouldRecoverDrainCells(job, 0));
            assertFalse(TaskManager.StopAndRecoveryPolicy.shouldRecoverDrainCells(job, 12));
            if (planned) assertTrue(run.waitingForCellsVisits > 0);
            assertEquals(!carried, run.drainSupply.pending());
            assertEquals(0, run.collectedOutput);
        }
    }

    @Test void onlyTankStoresOneLoadAndComesBackForTheRemainingOxygen() {
        quartzCapacity = 16000;
        var run = alreadySplit(8, 4, 4);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        var job = new ProductionJob(ProductionPlan.ok(INGOT, 8, List.of(run.stage), Map.of(), Map.of(), null));
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        var host = port(STORE);
        mc.thePlayer.posX = RIGHT.x;
        carry(10, quartz, 16000, 1);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 100);
            assertEquals(16000, quartz.fill(mc.thePlayer.inventory.getStackInSlot(10), Cell.oxygen(16000), true));
            visit(run, 200);
            setLevel(right, 12000);
            setLevel(left, 12000);
            output.setInventorySlotContents(0, new ItemStack(metal, 8, 11306));
            afterDeposit = () -> {};
            visit(run, 1000);
            assertTrue(run.drainSupply.pending());
            assertFalse(run.drainSupply.canUseNewCell(mc));
            assertEquals(8000, run.hatchReturns.at(LEFT).get("oxygen"));
            assertEquals(16000, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            var station = WorldStation.storage(STORE, "Oxygen");
            when(registry.getStationsOfType(StationType.STORAGE)).thenReturn(List.of(station));
            when(access.isStorageWritable(STORE, null)).thenReturn(true);
            when(access.isStorageReadable(STORE, null)).thenReturn(true);
            // 使用已有同种氧气的储罐，不依赖玩家允许写入空罐的选项。
            storage.canFillSlot(true);
            setLevel(storage, 1000);
            int before = storage.getFluidTank().getFluidAmount();
            try (var bridge = mockStatic(UnifiedStorageBridge.class);
                 var gtTank = mockStatic(GtStorageTank.class, CALLS_REAL_METHODS)) {
                bridge.when(() -> UnifiedStorageBridge.isDisposalTank(mc.theWorld, STORE)).thenReturn(true);
                bridge.when(() -> UnifiedStorageBridge.isGtDigitalTank(host)).thenReturn(true);
                bridge.when(() -> UnifiedStorageBridge.readTank(host)).thenAnswer(call ->
                        new UnifiedStorageBridge.TankReading(true, storage.getValue().copy()));
                bridge.when(() -> UnifiedStorageBridge.canReturnFluid(same(host), any())).thenReturn(true);
                gtTank.when(() -> GtStorageTank.matchesWindow(any(), same(host))).thenReturn(true);
                gtTank.when(() -> GtStorageTank.storageCapacity(host)).thenReturn(storage.getFluidTank().getCapacity());
                var store = assertInstanceOf(FluidDisposeAction.class, resumeReturn(job, run));
                assertTrue(store.isStorageReturn());
                finish(store);
                assertEquals(16000, storage.getFluidTank().getFluidAmount() - before);
            }
            finish(assertInstanceOf(MultiblockProcessAction.class, resumeReturn(job, run)));
            assertEquals(8000, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
            assertFalse(run.drainSupply.pending());
            assertEquals(8, run.collectedOutput);
        });
    }

    @Test void oldSixFourSplitCanUseMeasuredRoomOrSeparateCellsWithoutReloadingDust() {
        var run = alreadySplit(10, 6, 4);
        var single = carry(9, 10716, 1);
        assertSame(single, selected(run, RIGHT, 32000));
        assertSame(single, selected(run, LEFT, 32000));
        assertSame(single, selected(run, LEFT, 4000));
        var four = carry(10, 4000, 1);
        var six = carry(11, 6000, 1);
        assertSame(six, selected(run, RIGHT, 32000));
        assertEquals(6000, run.confirmFluidInput(RIGHT, OXYGEN, 6000, null));
        mc.thePlayer.inventory.setInventorySlotContents(11, null);
        assertSame(four, selected(run, LEFT, 32000));
        assertEquals(4000, run.confirmFluidInput(LEFT, OXYGEN, 4000, null));
        assertFalse(run.hasRemainingInputsToLoad());
        assertFalse(run.hasFluidReturns());
    }

    @Test void oldSixFourCanReuseOneTankButStillProtectsReservedItemsAndInitialOxygen() {
        var run = alreadySplit(10, 6, 4);
        run.sharedFluidDemandMb.put("oxygen", 52457);
        var single = carry(9, 10716, 1);
        assertSame(single, selected(run, RIGHT, 32000));
        assertSame(single, selected(run, LEFT, 32000));
        var other = carry(11, quartz, 4000, 1);
        var tank = new FluidSlotSyncHandler(new FluidTank(32000));
        assertSame(single, selected(run, RIGHT, tank, Map.of(ItemKeyAdapter.fromStack(other), 1)));
        assertNull(selected(run, RIGHT, tank, Map.of(ItemKeyAdapter.fromStack(single), 1,
                ItemKeyAdapter.fromStack(other), 1)));
        assertSame(single, selected(run, RIGHT, 32000));
        assertSame(other, selected(run, LEFT, 32000));
        assertNull(selected(run, RIGHT, tank.canDrainSlot(false), Map.of()));
        assertNull(selected(run, RIGHT, tank.canDrainSlot(true).phantom(true), Map.of()));
        run.confirmFluidInput(LEFT, OXYGEN, 4000, null);
        mc.thePlayer.inventory.setInventorySlotContents(11, null);
        run.recordInitialStandingInputFluid("oxygen", 716);
        assertNull(selected(run, RIGHT, 32000));
    }

    @Test void sixFourCirculatesTheOnlyTankWhenTheStoreHasNoMoreOxygen() {
        var run = alreadySplit(10, 6, 4);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        mc.thePlayer.posX = RIGHT.x;
        carry(9, quartz, 10716, 1);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 100);
            assertEquals(List.of(10716), pours);
            assertEquals(4716, run.hatchReturns.at(RIGHT).get("oxygen"));
            assertEquals(4000, run.remainingFluidsToLoad.get(OXYGEN));
            start(A);
            setLevel(right, 5716);
            visit(run, 200);
            assertTrue(refunds.isEmpty());
            setLevel(right, 4716);
            output.setInventorySlotContents(0, new ItemStack(metal, 6, 11306));
            visit(run, 300);
            assertEquals(List.of(new Refund(RIGHT, 4716)), refunds);
            assertEquals(4000, run.remainingFluidsToLoad.get(OXYGEN));
            visit(run, 400);
            assertEquals(List.of(10716, 4716), pours);
            assertEquals(716, run.hatchReturns.at(LEFT).get("oxygen"));
            setLevel(left, 716);
            output.setInventorySlotContents(0, new ItemStack(metal, 4, 11306));
            visit(run, 900);
            assertEquals(10, run.collectedOutput);
            assertEquals(716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasRemainingInputsToLoad());
            assertFalse(run.hasFluidReturns());
        });
    }

    @Test void sixFourCanFinishOnceAnotherCellArrives() {
        var run = alreadySplit(10, 6, 4);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.sharedFluidDemandMb.put("oxygen", 52457);
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        mc.thePlayer.posX = RIGHT.x;
        carry(9, aluminium, 10716, 1);
        carry(10, quartz, 4000, 1);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 200);
            assertEquals(List.of(4000, 10716), pours);
            assertEquals(4716, run.hatchReturns.at(RIGHT).get("oxygen"));
            assertTrue(run.hatchReturns.at(LEFT).isEmpty());
            assertFalse(run.hasRemainingInputsToLoad());
            setLevel(right, 4716);
            setLevel(left, 0);
            output.setInventorySlotContents(0, new ItemStack(metal, 10, 11306));
            ALL.forEach(member -> activity(member, false));
            visit(run, 2000);
            assertEquals(List.of(new Refund(RIGHT, 4716)), refunds);
            assertEquals(10, ProductionInventory.countSolidIncludingCursor(mc, INGOT));
            assertEquals(4716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
        });
    }

    @Test void fullBidirectionalHatchDrainsDirectlyAndNeverTakesAnotherPour() {
        var tank = new FluidSlotSyncHandler(new FluidTank(32000));
        var original = carry(10, quartz, 716, 1);
        setLevel(tank, 32000);
        assertTrue(FluidGuiHelper.canDrainInto(tank, original));
        assertFalse(FluidGuiHelper.canPourFrom(tank, original, "oxygen"));
        assertNull(FluidGuiHelper.refillPlan(tank, original, 32000));
        setLevel(tank, 26000);
        assertFalse(FluidGuiHelper.canDrainInto(tank, original));
        assertEquals(26000, FluidGuiHelper.refillPlan(tank, original, 26000).gain());
        assertNull(FluidGuiHelper.refillPlan(tank.canDrainSlot(false), original, 26000));
    }

    @Test void activeAndStagedAndOtherOrdersKeepDistinctOxygenFromBothHatches() {
        var run = alreadySplit(31, 16, 15);
        run.confirmFluidInput(RIGHT, OXYGEN, 10716, null);
        var active = new ActiveMachineRun(new ProductionPlan.PlannedStage(1, STEEL, B, 22, 22,
                Map.of(DUST, 22, OXYGEN, 22000), List.of()), 0);
        active.remainingFluidsToLoad.put(OXYGEN, 4000);
        var staged = new ProductionPlan.PlannedStage(2, STEEL, C, 12, 12, Map.of(DUST, 12, OXYGEN, 12000), List.of());
        var future = new ProductionPlan.PlannedStage(3, STEEL, D, 51, 51, Map.of(DUST, 51, OXYGEN, 51000), List.of());
        var plan = ProductionPlan.ok(INGOT, 116, List.of(run.stage, active.stage, staged, future), Map.of(), Map.of(), null);
        var reservations = new JobReservations(plan, new boolean[4], Map.of(0, run, 1, active));
        reservations.staged(2);
        reservations.queueStock(Map.of(), Map.of(OXYGEN, 16001));
        reservations.reserveSiblingFluids(run);
        assertEquals(83001, run.sharedFluidDemandMb.get("oxygen"));
        assertEquals(32001, run.committedFluidDemandMb.get("oxygen"));
        var full = carry(10, quartz, 32000, 2);
        assertNull(selected(run, RIGHT, 32000));
        assertNull(selected(run, LEFT, 32000));
        active.remainingFluidsToLoad.put(OXYGEN, 3999);
        reservations.reserveSiblingFluids(run);
        assertEquals(32000, run.committedFluidDemandMb.get("oxygen"));
        assertSame(full, selected(run, RIGHT, 32000));
        var tank = new FluidSlotSyncHandler(new FluidTank(32000));
        assertNull(selected(run, RIGHT, tank, Map.of(ItemKeyAdapter.fromStack(full), 1)));
        assertEquals(83000, run.sharedFluidDemandMb.get("oxygen"));
    }

    @Test void oneEmptyTankCanCollectIndependentReturnsInSeparateTrips() {
        var run = alreadySplit(31, 16, 15);
        run.sharedFluidDemandMb.put("oxygen", 83331);
        run.confirmFluidInput(RIGHT, OXYGEN, 10716, null);
        run.confirmFluidInput(RIGHT, OXYGEN, 31284, null);
        assertEquals(26000, run.hatchReturns.at(RIGHT).get("oxygen"));
        // 两只叠在一起的满罐部分倒出后不保证还能单独拿到原罐，需另有空罐。
        var full = carry(10, quartz, 32000, 2);
        var empty = carry(29, quartz, 0, 1);
        assertSame(full, selected(run, LEFT, 31284));
        carry(19, aluminium, 0, 1);
        assertSame(full, selected(run, LEFT, 31284));
        var tank = new FluidSlotSyncHandler(new FluidTank(31284));
        assertSame(full, selected(run, LEFT, tank, Map.of(ItemKeyAdapter.fromStack(empty), 1)));
        assertSame(full, selected(run, LEFT, 32000));
    }

    @Test void clearingInventoryProtectsIndependentReturnsAndSkipsUnrelatedPartialTanks() {
        var run = alreadySplit(31, 16, 15);
        run.confirmFluidInput(RIGHT, OXYGEN, 10716, null);
        run.confirmFluidInput(RIGHT, OXYGEN, 31284, null);
        run.confirmFluidInput(LEFT, OXYGEN, 32000, null);
        var plan = ProductionPlan.ok(INGOT, 31, List.of(run.stage), Map.of(), Map.of(), null);
        var reservations = new JobReservations(plan, new boolean[1], Map.of(0, run));
        adapter.when(() -> ItemKeyAdapter.toFluidStack(eq(OXYGEN), anyInt()))
                .thenAnswer(call -> Cell.oxygen(call.getArgument(1)));
        carry(10, quartz, 32000, 1);
        carry(11, quartz, 716, 1);
        carry(19, aluminium, 0, 1);
        carry(29, quartz, 0, 1);
        assertEquals(java.util.Set.of(19, 29), reservations.drainSlots(mc, null));
        run.drainSupply.request(LEFT, Cell.oxygen(17000), false, 0);
        assertEquals(java.util.Set.of(19, 29), reservations.drainSlots(mc, null));
        mc.thePlayer.inventory.setInventorySlotContents(29, null);
        run.partialHatchCarriers.put(RIGHT, mc.thePlayer.inventory.getStackInSlot(11).copy());
        assertEquals(java.util.Set.of(11, 19), reservations.drainSlots(mc, null));
    }

    @ParameterizedTest @CsvSource({"32000,26000", "64000,26716"})
    void oldSixteenFifteenSplitReturnsOnlyMeasuredExcess(int capacity, int refund) {
        var run = alreadySplit(31, 16, 15);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.sharedFluidDemandMb.put("oxygen", 83331);
        var player = mc.thePlayer;
        player.posX = RIGHT.x;
        player.posY = RIGHT.y;
        player.posZ = RIGHT.z;
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        when(registry.collectPlayerInventoryStock(player)).thenCallRealMethod();
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(capacity));
        var left = new FluidSlotSyncHandler(new FluidTank(32000));
        carry(19, aluminium, 10716, 1);
        carry(29, quartz, 0, 1);
        withBlastWindows(run, output, right, left, () -> {
            visit(run, 100);
            assertEquals(List.of(10716), pours);
            assertTrue(ItemKeyAdapter.isEmptyFluidContainer(player.inventory.getStackInSlot(19)));
            assertEquals(5284, run.parallel.limit(RIGHT, OXYGEN, 20284));
            assertEquals(15000, run.parallel.limit(LEFT, OXYGEN, 20284));
            start(A);
            setLevel(right, 716);
            output.setInventorySlotContents(0, new ItemStack(metal, 10, 11306));
            carry(10, quartz, 32000, 3);
            occupySlots(30);
            visit(run, 2000);
            assertEquals(List.of(10716, 5284 + refund, 32000), pours);
            assertEquals(10, run.collectedOutput);
            assertFalse(run.hasRemainingInputsToLoad());
            assertEquals(Map.of("oxygen", refund), run.hatchReturns.at(RIGHT));
            assertEquals(Map.of("oxygen", 17000), run.hatchReturns.at(LEFT));
            assertTrue(refunds.isEmpty());
            assertEquals(32000 + 26716 - refund, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            setLevel(right, right.getFluidTank().getFluidAmount() - 6000);
            setLevel(left, left.getFluidTank().getFluidAmount() - 15000);
            output.setInventorySlotContents(0, new ItemStack(metal, 21, 11306));
            ALL.forEach(member -> activity(member, false));
            int carried = 26716 - refund;
            if (carried > 0) afterDeposit = () ->
                    assertEquals(26716, right.getFluidTank().getFluidAmount());
            visit(run, 9000);
            assertEquals(List.of(OUT, RIGHT, LEFT), visits);
            assertEquals(List.of(new Refund(RIGHT, refund + carried), new Refund(LEFT, 17000)), refunds);
            if (carried > 0) assertEquals(List.of(10716, 5284 + refund, 32000, carried), pours);
            assertEquals(0, left.getFluidTank().getFluidAmount() + right.getFluidTank().getFluidAmount());
            assertEquals(31000, run.getPouredInputFluidMb("oxygen") - refund - 17000);
            assertEquals(31, ProductionInventory.countSolidIncludingCursor(mc, INGOT));
            assertFalse(run.hasFluidReturns());
            assertEquals(83331, run.sharedFluidDemandMb.get("oxygen"));
            assertEquals(75716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertEquals(7615, run.sharedFluidDemandMb.get("oxygen") - FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertEquals(1, ProductionInventory.slots(player.inventory.mainInventory).stream()
                    .filter(stack -> stack != null && stack.getItem() == quartz && quartz.getFluid(stack) != null
                            && quartz.getFluid(stack).amount == 32000).mapToInt(stack -> stack.stackSize).sum());
        });
    }

    @ParameterizedTest @CsvSource({"normal", "consumed", "restart", "otherSide", "afterDrain", "cannotDrain",
            "twoOwners", "before", "beforeClick", "afterClick", "unknownIncrease", "wrongAmount", "level", "cursor"})
    void lastPartialQuartzTankCanReclaimOnlyAfterAConfirmedFirstClick(String change) {
        var run = alreadySplit(31, 16, 15);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.sharedFluidDemandMb.put("oxygen", 83331);
        run.initialHatchFluids.put(RIGHT, new java.util.LinkedHashMap<>(Map.of("oxygen", 0)));
        run.confirmFluidInput(RIGHT, OXYGEN, 10716, null);
        run.confirmFluidInput(LEFT, OXYGEN, 15000, null);
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var output = port(OUT);
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        setLevel(right, 716);
        carry(10, quartz, 32000, 1);
        withBlastWindows(run, output, right, new FluidSlotSyncHandler(new FluidTank(32000)), () -> {
            visit(run, 100);
            assertEquals(List.of(31284), pours);
            assertEquals(716, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertEquals(Map.of("oxygen", 26000), run.hatchReturns.at(RIGHT));
            assertFalse(run.hasRemainingInputsToLoad());
            setLevel(right, change.equals("before") ? 25000 : 26000);
            output.setInventorySlotContents(0, new ItemStack(metal, 31, 11306));
            ALL.forEach(member -> activity(member, false));
            if (change.equals("level") || change.equals("cursor")) delayed = change;
            afterDeposit = () -> {
                assertEquals(change.startsWith("before") ? 25716 : 26716, right.getFluidTank().getFluidAmount());
                switch (change) {
                    case "consumed", "level", "cursor" -> setLevel(right, 25716);
                    case "restart" -> start(B);
                    case "twoOwners" -> {
                        start(A);
                        start(B);
                        setLevel(right, 24716);
                    }
                    case "wrongAmount" -> setLevel(right, 25999);
                    case "unknownIncrease" -> setLevel(right, 27716);
                    case "otherSide" -> start(D);
                    case "cannotDrain" -> right.canDrainSlot(false);
                }
            };
            if ("afterDrain".equals(change)) afterDrain = () -> start(B);
            if (!List.of("cannotDrain", "unknownIncrease", "wrongAmount").contains(change)) {
                if ("beforeClick".equals(change)) beforeClick = () -> setLevel(right, 25000);
                if ("afterClick".equals(change)) onDrain = () -> setLevel(right, 25716);
                visit(run, 3000);
                int amount = switch (change) {
                    case "before", "beforeClick", "consumed", "afterClick", "level", "cursor" -> 25716;
                    case "twoOwners" -> 24716;
                    default -> 26716;
                };
                assertEquals(List.of(new Refund(RIGHT, amount)), refunds);
                assertEquals(0, right.getFluidTank().getFluidAmount());
                assertEquals(amount, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
                assertFalse(run.hasFluidReturns());
                assertEquals(31, run.collectedOutput);
                assertFalse(run.hasRemainingInputsToLoad());
            } else {
                assertThrows(ClickReceipts.Hold.class, () -> visit(run, 3000));
                assertTrue(refunds.isEmpty());
                assertEquals(26000, run.hatchReturns.at(RIGHT).get("oxygen"));
            }
            assertEquals(List.of(31284, 716), pours);
            assertEquals(57000, run.getPouredInputFluidMb("oxygen"));
        });
    }

    @ParameterizedTest @CsvSource({"1000,716,cursor", "500,216,level", "284,0,cursor"})
    void lastBatchUsesTheRefundAndMayDrawOnTheOriginalTank(int due, int left, String delayPart) {
        var run = alreadySplit(31, 16, 15);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.initialHatchFluids.put(RIGHT, Map.of("oxygen", 0));
        run.confirmFluidInput(RIGHT, OXYGEN, 16000 + due, null);
        run.confirmFluidInput(LEFT, OXYGEN, 15000, null);
        run.partialHatchCarriers.put(RIGHT, carry(10, quartz, 716, 1).copy());
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        var output = port(OUT);
        output.setInventorySlotContents(0, new ItemStack(metal, 31, 11306));
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        setLevel(right, due);
        withBlastWindows(run, output, right, new FluidSlotSyncHandler(new FluidTank(32000)), () -> {
            delayed = delayPart;
            afterDeposit = () -> {
                assertEquals(due + 716, right.getFluidTank().getFluidAmount());
                start(B);
                setLevel(right, left);
            };
            visit(run, 2000);
            assertEquals(List.of(716), pours);
            assertEquals(left == 0 ? List.of() : List.of(new Refund(RIGHT, left)), refunds);
            assertEquals(0, right.getFluidTank().getFluidAmount());
            assertSame(quartz, mc.thePlayer.inventory.mainInventory[10].getItem());
            assertEquals(left, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
            assertFalse(run.hasRemainingInputsToLoad());
            assertEquals(31, run.collectedOutput);
        });
    }

    @ParameterizedTest @CsvSource({"0,1", "1,0", "1,1", "2,0", "2,1", "3,0"})
    void emptyTankReclaimsOnlyTheRemainingWholeBatchBalance(int before, int during) {
        var recipe = new RecipeStep("gt:gt.recipe.blastfurnace:6:gregtech:gt.metaitem.01@11306",
                RecipeStep.Kind.GT_MACHINE, MAP, 3, 11, 1700, false, false, 1200,
                List.of(IngredientSpec.consumed(DUST, 1), IngredientSpec.circuit(11),
                        IngredientSpec.consumed(OXYGEN, 3000)), null, false, INGOT, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, A, 4, 4,
                Map.of(DUST, 4, OXYGEN, 12000), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.parallel = new MultiblockBatch(stage, ALL);
        run.remainingItemsToLoad.put(DUST, 0);
        run.recordEmptyBeforeLoad(OUT);
        run.outputBoxesChecked = run.loadedOnce = true;
        run.initialHatchFluids.put(RIGHT, Map.of("oxygen", 0));
        run.confirmFluidInput(RIGHT, OXYGEN, 15000, null);
        run.confirmFluidInput(LEFT, OXYGEN, 6000, null);
        var right = new FluidSlotSyncHandler(new FluidTank(32000));
        var output = port(OUT);
        setLevel(right, 9000 - before * 3000);
        int tanks = before == 2 && during == 1 ? 2 : 1;
        carry(10, quartz, 0, tanks);
        var metal = new Item().setHasSubtypes(true);
        adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(metal)).thenReturn("gregtech:gt.metaitem.01");
        output.setInventorySlotContents(0, new ItemStack(metal, 4, 11306));
        withBlastWindows(run, output, right, new FluidSlotSyncHandler(new FluidTank(32000)), () -> {
            start(A);
            start(B);
            int net = 9000 - (before + during) * 3000;
            if (before == 2) delayed = "cursor";
            if (during > 0) onDrain = () -> setLevel(right, net);
            visit(run, 2000);
            assertEquals(net == 0 ? List.of() : List.of(new Refund(RIGHT, net)), refunds);
            if (net == 0) assertEquals(tanks, mc.thePlayer.inventory.mainInventory[10].stackSize);
            assertEquals(net, FluidGuiHelper.countFluidInPlayerInventory(mc, "oxygen"));
            assertFalse(run.hasFluidReturns());
            assertFalse(run.hasRemainingInputsToLoad());
            assertEquals(4, run.collectedOutput);
        });
    }

    @Test void oldSixteenFifteenSplitKeepsTheConfirmedPourAndTheOtherHatchDebt() {
        var run = alreadySplit(31, 16, 15);
        run.sharedFluidDemandMb.put("oxygen", 83331);
        assertEquals(10716, run.confirmFluidInput(RIGHT, OXYGEN, 10716, null));
        var full = carry(9, 32000, 3);
        assertEquals(20284, run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(5284, run.parallel.limit(RIGHT, OXYGEN, 20284));
        assertEquals(15000, run.parallel.limit(LEFT, OXYGEN, 20284));
        assertFalse(FluidGuiHelper.fitsHatchDemand(run, "oxygen", 5284, 32000, 32000, 96000));
        assertSame(full, selected(run, RIGHT, 32000));
        assertSame(full, selected(run, LEFT, 32000));
        // 同样的 83331 L 若已分给其他订单或在途工序，则不能临时借走其中一罐。
        run.committedFluidDemandMb.put("oxygen", 83331);
        assertNull(selected(run, RIGHT, 32000));
        assertNull(selected(run, LEFT, 32000));
        run.committedFluidDemandMb.clear();
        assertTrue(run.parallel.otherHatchNeeds(LEFT, OXYGEN).contains("5284"));
        var exact = carry(10, 5284, 1);
        assertSame(exact, selected(run, RIGHT, 32000));
        assertEquals(5284, run.confirmFluidInput(RIGHT, OXYGEN, 5284, null));
        assertEquals(16000, run.pouredHatchFluids.get(RIGHT).get("oxygen"));
        assertEquals(15000, run.remainingFluidsToLoad.get(OXYGEN));
        assertEquals(0, run.remainingItemsToLoad.get(DUST));
    }
}
