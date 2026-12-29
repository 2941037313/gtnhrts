package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 P2：PowerTicket 状态机（合法流转表、BLOCKED 非终结、取消保留已放线缆、重试语义）。 */
class PowerTicketStateTest {
    private static final BlockPos3 SINK = new BlockPos3(2, 0, 0);

    private static PowerTicket ticket() {
        return new PowerTicket("pw-1", "sp_World", 0, null,
                Collections.singletonList(PowerDemand.fallback(SINK, "machine", 1)), SINK, 1000L);
    }

    @Test
    void newTicketStartsInPlanning() {
        PowerTicket t = ticket();
        assertEquals(PowerTicket.State.PLANNING, t.state());
        assertFalse(t.isTerminal());
        assertEquals(1, t.sinks().size());
        assertEquals(SINK, t.stationPos());
        assertEquals(1000L, t.createdAt());
        assertEquals(1000L, t.updatedAt());
        assertEquals(0, t.attempts());
        assertFalse(t.state().isTerminal());
    }

    @Test
    void legalTransitionTableIsExact() {
        PowerTicket.State[] all = PowerTicket.State.values();
        for (PowerTicket.State from : all) {
            for (PowerTicket.State to : all) {
                boolean expected = expected(from, to);
                assertEquals(expected, PowerTicket.isLegalTransition(from, to),
                        from + " -> " + to + " (expected " + expected + ")");
            }
        }
    }

    private static boolean expected(PowerTicket.State from, PowerTicket.State to) {
        switch (from) {
            case PLANNING:
                return set(to, PowerTicket.State.PLACING, PowerTicket.State.BLOCKED,
                        PowerTicket.State.FAILED, PowerTicket.State.CANCELLED);
            case PLACING:
                return set(to, PowerTicket.State.CONNECTING, PowerTicket.State.VERIFYING,
                        PowerTicket.State.BLOCKED, PowerTicket.State.FAILED, PowerTicket.State.CANCELLED,
                        PowerTicket.State.PLANNING);
            case CONNECTING:
                return set(to, PowerTicket.State.VERIFYING, PowerTicket.State.BLOCKED,
                        PowerTicket.State.FAILED, PowerTicket.State.CANCELLED, PowerTicket.State.PLANNING);
            case VERIFYING:
                return set(to, PowerTicket.State.DONE, PowerTicket.State.BLOCKED, PowerTicket.State.FAILED,
                        PowerTicket.State.CANCELLED, PowerTicket.State.PLANNING);
            case BLOCKED:
                return set(to, PowerTicket.State.PLANNING, PowerTicket.State.FAILED, PowerTicket.State.CANCELLED);
            case FAILED:
                return set(to, PowerTicket.State.PLANNING);
            case CANCELLED:
                return set(to, PowerTicket.State.PLANNING);
            case DONE:
            default:
                return false;
        }
    }

    private static boolean set(PowerTicket.State to, PowerTicket.State... allowed) {
        return EnumSet.copyOf(Arrays.asList(allowed)).contains(to);
    }

    @Test
    void happyPathReachesDoneWhichIsFinal() {
        PowerTicket t = ticket();
        assertTrue(t.transition(PowerTicket.State.PLACING, "placing", 1001L));
        assertEquals(PowerTicket.State.PLACING, t.state());
        assertTrue(t.transition(PowerTicket.State.VERIFYING, "verifying", 1002L));
        assertTrue(t.markDone("verified", 1003L));
        assertEquals(PowerTicket.State.DONE, t.state());
        assertTrue(t.isTerminal());
        assertEquals("verified", t.detail());
        assertEquals(1003L, t.updatedAt());
        // DONE 不可重试、不可取消、不可再流转
        assertFalse(t.retry("retry", 1004L));
        assertFalse(t.cancel("cancel", 1004L));
        assertFalse(t.transition(PowerTicket.State.PLANNING, "again", 1005L));
        assertEquals(PowerTicket.State.DONE, t.state());
        assertEquals(1003L, t.updatedAt());
    }

    @Test
    void illegalTransitionDoesNotMutate() {
        PowerTicket t = ticket();
        assertTrue(t.transition(PowerTicket.State.PLACING, "placing", 1001L));
        long stamp = t.updatedAt();
        assertFalse(t.transition(PowerTicket.State.DONE, "skip verify", 9999L));
        assertEquals(PowerTicket.State.PLACING, t.state());
        assertEquals("placing", t.detail());
        assertEquals(stamp, t.updatedAt());
    }

    @Test
    void blockedIsNotTerminalAndKeepsPlacedCablesAndPlan() {
        PowerTicket t = ticket();
        BlockPos3 cable = new BlockPos3(1, 0, 0);
        t.incrementAttempts(1001L);
        assertTrue(t.transition(PowerTicket.State.PLACING, "placing", 1002L));
        assertTrue(t.addPlacedCable(cable, 1003L));
        assertTrue(t.block("NO_ROUTE", "no route", 20_000L, 1004L));
        assertEquals(PowerTicket.State.BLOCKED, t.state());
        assertFalse(t.isTerminal());
        assertTrue(t.state().isActive());
        assertEquals("NO_ROUTE", t.lastError());
        assertEquals(20_000L, t.nextRetryAt());
        assertEquals("no route", t.detail());
        assertTrue(t.placedCables().contains(cable));

        // 定时重试：BLOCKED → PLANNING（不清 attempts / 已放线缆）
        assertTrue(t.transition(PowerTicket.State.PLANNING, "timer retry", 21_000L));
        assertEquals(PowerTicket.State.PLANNING, t.state());
        assertEquals(1, t.attempts());
        assertTrue(t.placedCables().contains(cable));
    }

    @Test
    void explicitRetryResetsAttemptsAndWorksFromFailedOrCancelled() {
        PowerTicket failed = ticket();
        failed.incrementAttempts(1001L);
        failed.incrementAttempts(1002L);
        assertTrue(failed.fail("NO_SOURCE", "no source", 1003L));
        assertEquals(PowerTicket.State.FAILED, failed.state());
        assertTrue(failed.isTerminal());
        assertEquals(2, failed.attempts());
        assertTrue(failed.retry("manual retry", 1004L));
        assertEquals(PowerTicket.State.PLANNING, failed.state());
        assertEquals(0, failed.attempts());
        assertEquals(0L, failed.nextRetryAt());
        assertEquals("", failed.lastError());
        // retry 只能从 BLOCKED/FAILED/CANCELLED 发起
        assertFalse(failed.retry("again", 1005L));

        PowerTicket cancelled = ticket();
        cancelled.incrementAttempts(1001L);
        assertTrue(cancelled.cancel("cancelled", 1002L));
        assertEquals(PowerTicket.State.CANCELLED, cancelled.state());
        assertTrue(cancelled.isTerminal());
        assertTrue(cancelled.retry("retry", 1003L));
        assertEquals(PowerTicket.State.PLANNING, cancelled.state());
    }

    @Test
    void cancelKeepsAlreadyPlacedCablesButAllowsRetry() {
        PowerTicket t = ticket();
        BlockPos3 cable = new BlockPos3(1, 0, 0);
        t.incrementAttempts(1001L);
        assertTrue(t.transition(PowerTicket.State.PLACING, "placing", 1002L));
        assertTrue(t.addPlacedCable(cable, 1003L));
        assertTrue(t.cancel("user cancel", 1004L));
        assertEquals(PowerTicket.State.CANCELLED, t.state());
        assertTrue(t.isTerminal());
        assertTrue(t.placedCables().contains(cable), "cancel 只撤未完成投影；已放线缆保留");

        // 再次 cancel 不允许（取消由管理器做成幂等；状态机本身拒绝 CANCELLED → CANCELLED）
        assertFalse(t.cancel("again", 1005L));
        assertTrue(t.retry("retry", 1006L));
        assertEquals(PowerTicket.State.PLANNING, t.state());
        assertEquals(0, t.attempts());
        assertTrue(t.placedCables().contains(cable), "retry 后保留已放线缆供重规划复用");
    }

    @Test
    void placedCableSetOperations() {
        PowerTicket t = ticket();
        assertTrue(t.addPlacedCable(new BlockPos3(1, 0, 0), 1001L));
        assertFalse(t.addPlacedCable(new BlockPos3(1, 0, 0), 1002L), "add 幂等");
        assertTrue(t.addPlacedCable(new BlockPos3(2, 0, 0), 1003L));
        assertEquals(2, t.placedCables().size());
        // retain 只留计划内的格
        assertTrue(t.retainPlacedCables(Collections.singleton(new BlockPos3(2, 0, 0)), 1004L));
        assertEquals(Collections.singleton(new BlockPos3(2, 0, 0)), t.placedCables());
        assertTrue(t.removePlacedCable(new BlockPos3(2, 0, 0), 1005L));
        assertTrue(t.placedCables().isEmpty());
        assertFalse(t.removePlacedCable(new BlockPos3(2, 0, 0), 1006L));
        // getter 返回副本，外部不可变
        try {
            t.placedCables().add(new BlockPos3(3, 0, 0));
            throw new AssertionError("placedCables() view must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
    }

    @Test
    void hintsAndStationPosAreStored() {
        PowerTicket t = ticket();
        t.setHints("gt.recipe.macerator", 2, 120L);
        assertEquals("gt.recipe.macerator", t.recipeHint());
        assertEquals(2, t.recipeMinTier());
        assertEquals(120L, t.recipeEut());
        assertTrue(t.sinks().size() == 1);
        assertEquals(SINK, t.stationPos());
    }
}
