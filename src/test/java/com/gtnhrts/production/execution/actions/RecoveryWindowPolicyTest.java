package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.*;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryWindowPolicyTest {
    private static final BlockPos3 BUS = new BlockPos3(1, 64, 1);

    private static WorldStation machine(int x, boolean output) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), "gt.recipe.blastfurnace", "EBF",
                3, 1000, 2801, false, List.of(), output ? List.of() : List.of(BUS),
                output ? List.of(BUS) : List.of(), List.of(), List.of());
    }

    @Test void changingOrBlockingOnlyTheSecondControllerInvalidatesTheWholeVisit() {
        var left = machine(0, false);
        var right = machine(2, false);
        var owners = List.of(left, right);
        assertTrue(ownersStillValid(BUS, owners, Map.of(left.pos, left, right.pos, right)::get));
        assertFalse(ownersStillValid(BUS, owners, Map.of(left.pos, left)::get));
        assertFalse(ownersStillValid(BUS, owners, Map.of(left.pos, left, right.pos, machine(2, true))::get));
        assertFalse(ownersStillValid(BUS, List.of(left, machine(2, true)), Map.of(left.pos, left, right.pos, right)::get));
    }

    @Test void fourDrainsDoNotEndRecoveryWhileOutputRemains() {
        assertFalse(mustWaitForFluid(true, true, true, 4));
        assertTrue(mustWaitForFluid(true, true, false, 0));
        assertTrue(mustWaitForFluid(true, true, true, 64));
        assertFalse(mustWaitForFluid(false, true, false, 4));
        assertFalse(mustWaitForFluid(true, false, false, 4));
    }

    @Test void acceptedPickupAfterWindowLossAllowsNewOutputWithinOneStack() {
        assertEquals(26, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 36, true, true));
        assertEquals(0, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 75, true, true));
        assertEquals(24, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 34, true, true));
        assertEquals(0, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 20, true, true), "部分到账必须人工核对");
        assertEquals(0, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 10, true, true), "零增量不可凭空放行");
        assertEquals(0, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 34, false, true), "未获服务端 S32 确认不可放行");
        assertEquals(0, reconcileAcceptedPickupAfterWindowLoss(24, 64, 10, 34, true, false), "光标仍有物品不可放行");
    }
}
