package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.PortClickReceipt;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LineHandoffTest {
    private static final ItemKey INPUT = ItemKey.of("test:part");
    private static final ItemKey TARGET = ItemKey.of("test:box");

    @Test void receiptNeedsTheSubmittedWindowAndEveryMatchingReply() {
        var link = new Object();
        var receipt = PortClickReceipt.begin(link, 5);
        try {
            assertFalse(receipt.accepted());
            receipt.capture(() -> {
                PortClickReceipt.sent(link, 5, (short) 2);
                PortClickReceipt.sent(link, 5, (short) 3);
            });
            PortClickReceipt.confirmed(link, 5, (short) 2, true);
            PortClickReceipt.confirmed(link, 6, (short) 3, true);
            assertFalse(receipt.accepted());
            PortClickReceipt.confirmed(link, 5, (short) 3, true);
            assertTrue(receipt.accepted());
            receipt.capture(() -> PortClickReceipt.sent(link, 5, (short) 4));
            PortClickReceipt.confirmed(link, 5, (short) 4, false);
            assertFalse(receipt.accepted());
        } finally {
            receipt.clear();
        }
    }

    @Test void inventoryOnlyChangesAndOversizedDebitsCannotSettleAPort() {
        var move = new LinePortInventory.PendingMove(null, INPUT, 4000, 2000);
        assertEquals(0, move.confirmed(6000, 0, 1000, false));
        assertEquals(0, move.confirmed(6000, 1, 1000, false));
        assertEquals(0, move.confirmed(7000, 3, 1000, false));
        assertEquals(2000, move.confirmed(6000, 2, 1000, false));
        assertEquals(2000, move.confirmed(2000, 2, 1000, true));
        assertEquals(0, move.delivered(1000));
        assertEquals(2000, move.confirmed(7000, 2, 1000, false, true));
        assertEquals(0, move.confirmed(5000, 2, 1000, false, true));
        assertEquals(0, move.confirmed(7000, 3, 1000, false, true));
        assertEquals(0, move.confirmed(3000, 2, 1000, true, true));
        var cell = new LinePortInventory.PendingMove(null, ItemKey.fluid("water"), 4000, 2000);
        assertEquals(0, cell.confirmed(7000, 2, 1000, false, true));
    }

    @Test void withdrawnBatchesAreBoundedByWhatTheLineActuallyReceived() {
        var port = new BlockPos3(2, 64, 1);
        var line = ProductionLine.blackBox("gear", "Gear", null,
                List.of(ProductionLine.PortBinding.generic(port, ProductionLine.PortRole.INPUT_PORT)),
                List.of(ProductionLine.PortBinding.generic(port.offset(1, 0, 0), ProductionLine.PortRole.OUTPUT_PORT)),
                List.of());
        var recipe = new RecipeStep("gear", RecipeStep.Kind.BLACKBOX_LINE, line.virtualStationMachineId(), 1, -1,
                40, List.of(IngredientSpec.consumed(INPUT, 2)), List.of(), false, TARGET, 3, List.of());
        var stage = new PlannedStage(0, recipe, WorldStation.gtMachine(port, "test:press", "Press", 1, 1, -1),
                4, 12, Map.of(INPUT, 8), List.of());
        var run = new ActiveMachineRun(stage, 1);
        run.boundLine = line;
        run.loadedOnce = true;
        var pickup = new ProductionLineAction(run, line, ProductionLineAction.Mode.COLLECT_OR_TOPUP);
        assertEquals(0, pickup.remainingToHarvest());
        run.remainingItemsToLoad.put(INPUT, 5);
        assertEquals(3, pickup.remainingToHarvest());
        pickup.recordCollected(3);
        assertEquals(0, pickup.remainingToHarvest());
        run.remainingItemsToLoad.clear();
        assertEquals(9, pickup.remainingToHarvest());
        assertEquals(2, LineExecutionPolicy.computeFullyFedBatches(3, Map.of(INPUT, 5), Map.of(INPUT, 1), Map.of()));
        assertEquals(3, LineExecutionPolicy.computeFullyFedBatches(3, Map.of(INPUT, 2), Map.of(), Map.of()));
    }

    @Test void blackBoxCannotReleaseUntilAllDeclaredOutputsWereReceived() {
        var pos = new BlockPos3(1, 64, 1);
        var water = ItemKey.fluid("water");
        var line = ProductionLine.blackBox("test", "test", null,
                List.of(ProductionLine.PortBinding.generic(pos, ProductionLine.PortRole.INPUT_PORT)),
                List.of(ProductionLine.PortBinding.generic(pos.up(), ProductionLine.PortRole.OUTPUT_PORT)), List.of());
        var recipe = new RecipeStep("test", RecipeStep.Kind.BLACKBOX_LINE, line.virtualStationMachineId(), 0,-1,20,
                List.of(IngredientSpec.consumed(INPUT,1)),List.of(),false,TARGET,1,List.of(new RecipeStep.ItemAmount(water, 300)));
        var run = new ActiveMachineRun(new PlannedStage(0,recipe,WorldStation.productionLine(line),2,2,Map.of(INPUT,2), List.of()),0);
        run.boundLine=line;
        run.collectedOutput=2;
        run.lineExtras.put(water,599);
        assertFalse(run.canReleaseStation());
        assertTrue(run.pendingLineOutput().contains("599/600"));
        run.lineExtras.put(water,600);
        assertTrue(run.canReleaseStation());
    }
}
