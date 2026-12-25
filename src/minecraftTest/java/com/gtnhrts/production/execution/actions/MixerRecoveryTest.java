package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.lines.MachineIoProgress;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MixerRecoveryTest {
    private final Item dust = new Item();
    private final String id = ItemKeyAdapter.getCachedRegistryId(dust);
    private final ItemKey nickel = ItemKey.of(id, 2034, "镍粉");
    private final ItemKey manganese = ItemKey.of(id, 2031, "锰粉");
    private final ItemKey chrome = ItemKey.of(id, 2030, "铬粉");
    private final ItemKey iron = ItemKey.of(id, 2032, "铁粉");
    private static final BlockPos3 MACHINE = new BlockPos3(27, 65, 73);
    private static final BlockPos3 BARREL = MACHINE.offset(0, 1, 0);
    private static final BlockPos3 TERMINAL = new BlockPos3(24, 66, 40);

    private ActiveMachineRun mixer(boolean externalInput) {
        var machine = WorldStation.gtMachine(MACHINE, "gtnr.recipe.modern_mixer", "进阶搅拌机", 2, 1, -1);
        var recipe = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, machine.machineId, 2, -1, 900,
                List.of(IngredientSpec.consumed(nickel, 1), IngredientSpec.consumed(manganese, 1),
                        IngredientSpec.consumed(chrome, 1), IngredientSpec.consumed(iron, 6)),
                List.of(), false, ItemKey.of(id, 2306, "不锈钢粉"), 9, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, machine, 8, 72,
                Map.of(nickel, 8, manganese, 8, chrome, 8, iron, 48), List.of()), 0);
        run.boundLine = ProductionLine.singleMachineProxy("mixer", "外置 IO", MACHINE,
                externalInput ? List.of(ProductionLine.PortBinding.generic(MACHINE.offset(1, 0, 0),
                        ProductionLine.PortRole.INPUT_PORT)) : List.of(),
                List.of(ProductionLine.PortBinding.generic(BARREL, ProductionLine.PortRole.OUTPUT_PORT)), null);
        return run;
    }

    @Test
    void outputOnlyChecksBarrelBeforeDirectLoadThenCollectsBothStacks() {
        var run = mixer(false);
        var check = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.COLLECT_OR_TOPUP);
        assertTrue(check.checksBeforeDirectLoad());
        assertEquals(BARREL, check.getCurrentHighlightPos());
        assertEquals(0, check.remainingToHarvest());
        run.baselineOutputSnapshot.put(BARREL, 0);
        assertFalse(run.needsOutputCheckBeforeDirectLoad());
        assertFalse(run.loadedOnce);
        run.remainingItemsToLoad.replaceAll((k, v) -> 0);
        run.loadedOnce = true;
        var collect = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.COLLECT_OR_TOPUP);
        assertFalse(collect.checksBeforeDirectLoad());
        assertEquals(0, run.fedShadowBatches);
        assertEquals(72, collect.remainingToHarvest());
        var player = new InventoryPlayer(null);
        player.mainInventory[9] = new ItemStack(dust, 59, 2306);
        var barrel = new InventoryBasic("木桶", false, 27);
        barrel.setInventorySlotContents(0, new ItemStack(dust, 64, 2306));
        barrel.setInventorySlotContents(1, new ItemStack(dust, 8, 2306));
        var slots = ContainerSlotAdapter.inspect(new ContainerChest(player, barrel), null, null);
        assertEquals(27, slots.storageSlots.size());
        int live = LinePortInventory.countInOutputSlots(slots.storageSlots, run.stage.recipe.primaryOutput);
        assertEquals(72, live);
        var receipt = new MachineIoProgress.OutputWindow(59, LineExecutionPolicy.computeClampableHarvest(
                run.boundLine.mode, collect.remainingToHarvest(), live, run.baselineOutputSnapshot.get(BARREL)));
        collect.recordCollected(receipt.received(59 + 64));
        collect.recordCollected(receipt.received(59 + 64));
        assertEquals(8, collect.remainingToHarvest());
        assertEquals(8, LineExecutionPolicy.computeClampableHarvest(run.boundLine.mode,
                collect.remainingToHarvest(), 8, 0));
        collect.recordCollected(receipt.received(59 + 64 + 8));
        assertEquals(72, run.collectedOutput);
        assertTrue(run.isComplete());
    }

    @Test
    void partialFeedCannotTakeOldStockOrUnfedBatches() {
        var run = mixer(false);
        run.baselineOutputSnapshot.put(BARREL, 13);
        run.loadedOnce = true;
        run.remainingItemsToLoad.replaceAll((k, v) -> k.equals(iron) ? 27 : 0);
        var collect = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.COLLECT_OR_TOPUP);
        assertEquals(27, collect.remainingToHarvest());
        assertEquals(0, LineExecutionPolicy.computeClampableHarvest(run.boundLine.mode, 27, 13, 13));
        assertEquals(9, LineExecutionPolicy.computeClampableHarvest(run.boundLine.mode, 27, 22, 13));
        run.remainingItemsToLoad.put(iron, 0);
        assertEquals(72, collect.remainingToHarvest());
        assertFalse(run.needsOutputCheckBeforeDirectLoad());
        var twoPorts = mixer(true);
        twoPorts.remainingItemsToLoad.replaceAll((k, v) -> 0);
        twoPorts.fedShadowBatches = 2;
        assertEquals(2, twoPorts.batchesAvailableForHarvest());
    }

    @Test
    void sameDustCountsOnceAndDifferentMetadataStillBlocks() {
        var run = mixer(false);
        var load = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, Map.of());
        assertEquals(nickel, load.matchingInput(new ItemStack(dust, 5, 2034)));
        assertEquals(iron, load.matchingInput(new ItemStack(dust, 3, 2032)));
        assertNull(load.matchingInput(new ItemStack(dust, 5, 2306)));
        var inMachine = Map.of(nickel, 5, manganese, 5, chrome, 5, iron, 3);
        assertTrue(run.creditInitialSolids(inMachine));
        assertFalse(run.creditInitialSolids(inMachine));
        assertEquals(Map.of(nickel, 3, manganese, 3, chrome, 3, iron, 45), run.remainingItemsToLoad);
        assertEquals(0, run.batchesAvailableForHarvest());
        assertFalse(mixer(true).creditInitialSolids(inMachine));
    }

    @Test
    void closingInventoryMidWithdrawalKeepsTheOriginalTerminalAndRemainingDemand() {
        var fetch = new StorageFetchAction(TERMINAL, Map.of(iron, 21, chrome, 8), MACHINE);
        fetch.beginWithdrawal(iron, 12);
        assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(12, true));
        assertEquals(0, fetch.getTotalFetchedCount());
        assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(13, false));
        assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(13, true));
        assertEquals(TERMINAL, fetch.getChestPos());
        assertEquals(MACHINE, fetch.getNextTargetHint());
        assertEquals(1, fetch.getTotalFetchedCount());
        assertFalse(fetch.canTryOtherStorage());
        assertTrue(fetch.diagnosticDetail().contains("=20"));
        assertTrue(fetch.diagnosticDetail().contains("reopen=1"));
        fetch.beginWithdrawal(iron, 13);
        assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(33, true));
        fetch.beginWithdrawal(chrome, 0);
        assertEquals(IExecutionStep.Status.DONE, fetch.resumeInterruptedTerminal(8, true));
        assertEquals(29, fetch.getTotalFetchedCount());
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
    }

    @Test
    void magnetDoesNotInflateOrCancelAnIndependentlyConfirmedTerminalWithdrawal() {
        var fetch = new StorageFetchAction(TERMINAL, Map.of(iron, 64));
        var sample = new ItemStack(dust, 1, 2032);
        var before = new UnifiedStorageBridge.Ae2Snapshot(UnifiedStorageBridge.Ae2Status.AVAILABLE,
                List.of(new UnifiedStorageBridge.StoredEntry(sample, 99)), 10);
        fetch.beginWithdrawal(iron, 8, before);
        assertFalse(fetch.confirmWithdrawal(73, before));
        assertEquals(0, fetch.getTotalFetchedCount());
        var after = new UnifiedStorageBridge.Ae2Snapshot(UnifiedStorageBridge.Ae2Status.AVAILABLE,
                List.of(new UnifiedStorageBridge.StoredEntry(sample, 35)), 11);
        assertTrue(fetch.confirmWithdrawal(73, after));
        assertEquals(64, fetch.getTotalFetchedCount());
        assertEquals(IExecutionStep.Status.DONE, fetch.resumeInterruptedTerminal(73, true));
    }

    @Test
    void foreignInventoryGainCannotSatisfyASmallerPendingWithdrawal() {
        var fetch = new StorageFetchAction(WorldStation.AE2_WIRELESS_POS, Map.of(iron, 3));
        fetch.beginWithdrawal(iron, 0);
        assertEquals(IExecutionStep.Status.FAILED, fetch.resumeInterruptedTerminal(19, true));
        assertEquals(0, fetch.getTotalFetchedCount());
        assertFalse(fetch.canTryOtherStorage());
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
    }

    @Test
    void aCursorBatchCannotBeCreditedFromAMagnetOrReplayedAfterWindowLoss() {
        var fetch = new StorageFetchAction(TERMINAL, Map.of(iron, 20));
        var transfer = new UnifiedStorageBridge.Ae2Transfer(new ItemStack(dust, 1, 2032), 16, 16, true);
        fetch.beginWithdrawal(iron, 7, null, transfer);
        for (int t = 1; t < Ae2SyncWindow.MAX_TICKS; t++)
            assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(23, true));
        assertEquals(IExecutionStep.Status.FAILED, fetch.resumeInterruptedTerminal(23, true));
        assertEquals(0, fetch.getTotalFetchedCount());
        assertFalse(fetch.canTryOtherStorage());
    }

    @Test
    void firstUnconfirmedWithdrawalStopsAndLatePacketsCannotReopenTheWindow() {
        var fetch = new StorageFetchAction(WorldStation.AE2_WIRELESS_POS, Map.of(iron, 20));
        fetch.beginWithdrawal(iron, 7);
        for (int t = 1; t < Ae2SyncWindow.MAX_TICKS; t++)
            assertEquals(IExecutionStep.Status.RUNNING, fetch.resumeInterruptedTerminal(7, true));
        assertEquals(IExecutionStep.Status.FAILED, fetch.resumeInterruptedTerminal(7, true));
        assertEquals(IExecutionStep.Status.FAILED, fetch.resumeInterruptedTerminal(27, true));
        assertTrue(fetch.diagnosticDetail().contains("reopen=0"));
        assertFalse(fetch.canTryOtherStorage());
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
        assertEquals(0, fetch.getTotalFetchedCount());
    }
}
