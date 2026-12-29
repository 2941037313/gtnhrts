package com.gtnhrts.interaction.click;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StackTransferPlanTest {
    @Test void exactAndHalfStacksNeedTwoClicksAndNeighboursNeedThree() {
        assertEquals(2, StackTransferPlan.shortest(64, 0, 32, 64, 64).size());
        assertEquals(2, StackTransferPlan.shortest(17, 0, 9, 64, 64).size());
        assertEquals(3, StackTransferPlan.shortest(64, 0, 31, 64, 64).size());
        assertEquals(3, StackTransferPlan.shortest(64, 0, 63, 64, 64).size());
        assertTrue(StackTransferPlan.shortest(64, 62, 3, 64, 64).isEmpty());
    }

    @Test void everyRemainderIsConservedAndMachineInputsNeverReceiveExtra() {
        for (int source : new int[]{7, 16, 35, 64}) {
            for (int target : new int[]{0, 9, 33}) {
                for (int count = 1; count <= Math.min(source, 64 - target); count++) {
                    simulate(source, target, count, false);
                    simulate(source, target, count, true);
                }
            }
        }
    }

    private static void simulate(int source, int target, int count, boolean reversible) {
        var steps = StackTransferPlan.shortest(source, target, count, 64, 64, reversible);
        assertTrue(steps.size() <= 2 + Math.min(count, source - count));
        int[] slots = {source, target};
        int cursor = 0;
        for (var step : steps) {
            assertEquals(slots[0], step.source());
            assertEquals(slots[1], step.target());
            assertEquals(cursor, step.cursor());
            int slot = step.fromSource() ? 0 : 1;
            if (cursor == 0) {
                assertTrue(reversible || slot == 0);
                cursor = step.button() == 0 ? slots[slot] : (slots[slot] + 1) / 2;
                slots[slot] -= cursor;
            } else {
                int moved = Math.min(64 - slots[slot], step.button() == 0 ? cursor : 1);
                slots[slot] += moved;
                cursor -= moved;
            }
            assertTrue(slots[1] >= target && (reversible || slots[1] <= target + count));
        }
        assertEquals(0, cursor);
        assertArrayEquals(new int[]{source - count, target + count}, slots);
    }

    @Test void topOffLeavesTheExactRemainderForTheSource() {
        var steps = StackTransferPlan.shortest(64, 26, 38, 64, 64, false);
        var progress = new GuiClickDriver.InputProgress(64);
        assertEquals(3, steps.size());
        assertTrue(progress.accepts(steps.get(0), 26, 64));
        assertEquals(new StackTransferPlan.Step(false, 0, 0, 26, 64), steps.get(1));
        assertTrue(progress.accepts(steps.get(1), 26, 64));
        assertEquals(new StackTransferPlan.Step(true, 0, 0, 64, 26), steps.get(2));
        assertTrue(progress.accepts(steps.get(2), 41, 64));
    }

    @Test void topOffReplacesConsumptionButRejectsRefillsAndChangedLimit() {
        var step = StackTransferPlan.shortest(64, 26, 38, 64, 64, false).get(1);
        var progress = new GuiClickDriver.InputProgress(64);
        assertTrue(progress.accepts(step, 25, 64));
        assertEquals(1, progress.extra());
        assertTrue(progress.accepts(step, 0, 64));
        assertEquals(26, progress.extra());
        assertFalse(progress.accepts(step, 27, 64));
        assertFalse(progress.accepts(step, 26, 63));
        assertFalse(progress.accepts(new StackTransferPlan.Step(false, 1, 0, 64, 4), 63, 64));
    }

    @Test void topOffRecomputesEveryPossibleReturnWithoutExceedingBusQuotas() {
        var step = StackTransferPlan.shortest(64, 21, 43, 64, 64, false).get(1);
        for (int count = 0; count <= 21; count++) {
            var single = new GuiClickDriver.InputProgress(64);
            assertTrue(single.accepts(step, count, 64));
            assertEquals(count, step.cursor() - 43 - single.extra());
            var bus = new GuiClickDriver.InputProgress(64, false);
            assertEquals(count == 21, bus.accepts(step, count, 64));
        }
    }

    @Test void regularDepositsTolerateConsumptionButNeverRefills() {
        var progress = new GuiClickDriver.InputProgress(64);
        assertTrue(progress.accepts(new StackTransferPlan.Step(false, 0, 32, 12, 32), 10, 64));
        var one = new StackTransferPlan.Step(false, 1, 0, 44, 32);
        assertFalse(progress.accepts(one, 43, 64));
        assertTrue(progress.accepts(one, 42, 64));
        assertFalse(progress.accepts(new StackTransferPlan.Step(false, 0, 0, 45, 0), 43, 64));
    }
}
