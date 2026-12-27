package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.PortClickReceipt;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MachineIoReceiptTest {
    @Test
    void matchingOutputCountsAreUnsafeIfChestsMergeOrSplitAfterLoading() {
        var chest = new BlockPos3(30, 65, 5);
        var partner = chest.offset(1, 0, 0);
        var station = WorldStation.gtMachine(chest.up(), "gt.recipe.mixer", "Mixer", 1, 1, -1);
        var recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(), List.of(), false, ItemKey.of("test:mixed"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(), List.of()), 0);
        assertTrue(ProductionLineAction.outputChestMatches(run, chest, partner, partner));
        assertFalse(ProductionLineAction.outputChestMatches(run, chest, null, partner));
        run.baselineOutputSnapshot.put(chest, 8);
        assertFalse(ProductionLineAction.outputChestMatches(run, chest, partner, partner));
        run.baselineChestPartners.put(chest, partner);
        assertTrue(ProductionLineAction.outputChestMatches(run, chest, partner, partner));
        assertFalse(ProductionLineAction.outputChestMatches(run, chest, null, null));
    }

    @Test
    void allClicksInThisMoveNeedTheirOwnServerReply() {
        Object connection = new Object();
        PortClickReceipt r = PortClickReceipt.begin(connection, 5);
        try {
            PortClickReceipt.sent(connection, 5, (short) 8);
            r.capture(() -> {
                PortClickReceipt.sent(connection, 4, (short) 9);
                PortClickReceipt.sent(connection, 5, (short) 10);
                PortClickReceipt.sent(connection, 5, (short) 11);
            });
            assertTrue(r.waiting());
            PortClickReceipt.confirmed(new Object(), 5, (short) 10, true);
            PortClickReceipt.confirmed(connection, 4, (short) 10, false);
            PortClickReceipt.confirmed(connection, 5, (short) 8, false);
            PortClickReceipt.confirmed(connection, 5, (short) 11, true);
            assertTrue(r.waiting());
            assertFalse(r.rejected());
            PortClickReceipt.confirmed(connection, 5, (short) 10, true);
            assertFalse(r.waiting());
            PortClickReceipt.confirmed(connection, 5, (short) 10, false);
            assertFalse(r.rejected());
        } finally {
            r.clear();
        }
        assertFalse(PortClickReceipt.active());
    }

    @Test
    void rejectedClickStopsTheMoveEvenIfLaterClicksWereNotAcknowledged() {
        Object connection = new Object();
        PortClickReceipt r = PortClickReceipt.begin(connection, 7);
        try {
            r.capture(() -> {
                PortClickReceipt.sent(connection, 7, Short.MAX_VALUE);
                PortClickReceipt.sent(connection, 7, Short.MIN_VALUE);
            });
            PortClickReceipt.confirmed(connection, 7, Short.MAX_VALUE, false);
            assertTrue(r.rejected());
            assertFalse(r.waiting());
        } finally {
            r.clear();
        }
        PortClickReceipt next = PortClickReceipt.begin(connection, 7);
        try {
            PortClickReceipt.confirmed(connection, 7, Short.MIN_VALUE, false);
            assertFalse(next.rejected());
        } finally {
            next.clear();
        }
    }
}
