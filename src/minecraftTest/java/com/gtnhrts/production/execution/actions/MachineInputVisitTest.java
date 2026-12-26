package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.execution.actions.MachineProcessAction.Mode;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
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
import org.mockito.MockedStatic;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MachineInputVisitTest {
    private final Minecraft mc = mock(Minecraft.class);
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

    // Enter the same phase that follows walking, opening and circuit configuration.
    private MachineProcessAction visit(ActiveMachineRun run, Mode mode) throws Exception {
        var action = new MachineProcessAction(run, mode, true, Map.of());
        String phase = mode == Mode.COLLECT_OR_TOPUP ? "WAIT_AND_COLLECT" : "INSERT_INPUTS";
        for (var pair : Map.<String, Object>of("phase", phase, "machineWindow", window, "machineWindowId", 5,
                "machineTile", host, "openedMachine", true).entrySet()) {
            var field = MachineProcessAction.class.getDeclaredField(pair.getKey());
            field.setAccessible(true);
            field.set(action, field.getType().isEnum() ? Arrays.stream(field.getType().getEnumConstants())
                    .filter(v -> v.toString().equals(phase)).findFirst().orElseThrow() : pair.getValue());
        }
        return action;
    }

    private IExecutionStep.Status finish(MachineProcessAction action) {
        for (int t = 0; t < 90; t++) {
            var result = action.tick(mc);
            if (result != RUNNING) return result;
        }
        return fail("visit did not finish: " + action.diagnosticDetail());
    }

    @ParameterizedTest @EnumSource(Mode.class)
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

    @Test void preloadedPartialBatchIsNotDoubleCountedOrReassigned() throws Exception {
        var run = run(2);
        machine.setInventorySlotContents(0, new ItemStack(ingots.getItem(), 1));
        var action = visit(run, Mode.LOAD_ONLY);
        assertEquals(FAILED, finish(action));
        assertEquals(43, run.remainingItemsToLoad.get(key));
        assertFalse(action.canReassignBeforeLoad());
        assertTrue(action.getFailureReason().contains("1/44"), action.getFailureReason());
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

    @Test void repeatedVisitsWithoutStockExplainTheMissingTopUp() throws Exception {
        var run = run(2);
        run.loadedOnce = true;
        run.collectedOutput = 1;
        run.remainingItemsToLoad.put(key, 42);
        run.emptyCollectVisits = 3;
        bag.setInventorySlotContents(10, null);
        var action = visit(run, Mode.COLLECT_OR_TOPUP);
        assertEquals(FAILED, finish(action));
        assertTrue(action.getFailureReason().contains("2/44"), action.getFailureReason());
        var report = TaskReport.problem(TaskReport.State.HELD, "", "", action.getFailureReason(), "");
        assertTrue(report.advice().contains("仓储") || report.advice().contains("storage"), report.advice());
        verifyNoInteractions(mc.playerController);
    }

    @Test void losingPermissionWhileWaitingCancelsBeforeAnyClick() throws Exception {
        var action = visit(run(1), Mode.LOAD_ONLY);
        assertEquals(RUNNING, action.tick(mc));
        when(rules.canOperateDirectly(station)).thenReturn(false);
        allowed = true;
        assertEquals(FAILED, action.tick(mc));
        assertFalse(action.canReassignBeforeLoad());
        verifyNoInteractions(mc.playerController);
    }
}
