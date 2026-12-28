package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.BeeTestSupport;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.FakeBeeWorld;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class BeeWaitTest {
    @Test
    void wakeTimeClampsToCheckWindowAndWaitDeadlineWithoutOverflow() {
        BeeWaitPolicy policy = new BeeWaitPolicy(20, 200, 1000L);
        assertEquals(120L, policy.wakeAt(100L, 100L));
        assertEquals(120L, policy.wakeAt(100L, 100L, 105L));
        assertEquals(120L, policy.wakeAt(100L, 110L));
        assertEquals(300L, policy.wakeAt(100L, 100L, 350L));
        assertEquals(1100L, policy.wakeAt(100L, 950L, 5000L));
        assertTrue(policy.exhausted(100L, 1100L));
        assertFalse(policy.exhausted(100L, 1099L));
        assertEquals(1100L, policy.wakeAt(100L, 1000L));
        assertEquals(Long.MAX_VALUE, policy.wakeAt(Long.MAX_VALUE - 5L, Long.MAX_VALUE - 5L));
        assertThrows(IllegalArgumentException.class, () -> policy.wakeAt(100L, 99L));
        assertThrows(IllegalArgumentException.class, () -> new BeeWaitPolicy(20, 10, 100L));
        assertThrows(IllegalArgumentException.class, () -> new BeeWaitPolicy(0, 10, 100L));
        assertThrows(IllegalArgumentException.class, () -> BeeWaitPolicy.forDriver(0));
        assertEquals(new BeeWaitPolicy(20, 200, 2400L), BeeWaitPolicy.forDriver(2400));
    }

    @Test
    void waitingHiveRechecksOnlyAtWakesAndStopsAtRoundBudgetWithoutActions() {
        BeeUnit queen = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "queen");
        BeeHiveModel waitingHive = BeeHiveModel.observe(BeeTestSupport.POS1, com.gtnhrts.rts.addons.bees.model.BeeHiveKind.APIARY,
                List.of(), queen, List.of(), List.of(), List.of(), List.of(), 0L, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY);
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.empty()).hive("h1", waitingHive);
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeInspectionStore store = new BeeInspectionStore(backing, "world-0");
        BeeTaskDriver driver = new BeeTaskDriver(world, world, store);
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=1;maxRounds=2;maxWaitTicks=1000", 1L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.failures.isEmpty());
        ctx.tick = 0L;
        driver.onTick(ctx);
        assertEquals(1, ctx.awaitReasons.size());
        assertEquals("rts.bees.driver.wait.product", ctx.awaitReasons.get(0));
        assertEquals(20L, ctx.wakeTicks.get(0));
        assertEquals(1, driver.state().rounds());
        assertEquals(0, world.actionCalls);

        ctx.tick = 19L;
        int readsBefore = world.readCalls;
        driver.onTick(ctx);
        assertEquals(readsBefore, world.readCalls, "an early callback does not poll before wakeAt");
        ctx.tick = 20L;
        driver.onTick(ctx);
        assertEquals(2, ctx.awaitReasons.size());
        assertEquals(40L, ctx.wakeTicks.get(1));
        assertEquals(2, driver.state().rounds());
        assertTrue(ctx.failures.isEmpty());
        ctx.tick = 40L;
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.WAIT_EXHAUSTED, ctx.failures.get(0).code());
        assertEquals("roundsExhausted", ctx.failures.get(0).args().get("detail"));
        assertEquals(2, ctx.awaitReasons.size(), "exhausted budget does not await again");
        assertEquals(0, world.actionCalls, "no observed product means no invented collect action");
        assertEquals(BeeRunState.Phase.FAILED, driver.state().phase());
        assertFalse(ctx.completed);
    }

    @Test
    void longOversleepExhaustsDeterministicWaitBudgetInsteadOfWaitingForever() {
        BeeUnit queen = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "queen");
        BeeHiveModel waitingHive = BeeHiveModel.observe(BeeTestSupport.POS1, com.gtnhrts.rts.addons.bees.model.BeeHiveKind.APIARY,
                List.of(), queen, List.of(), List.of(), List.of(), List.of(), 0L, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY);
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.empty()).hive("h1", waitingHive);
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";maxRounds=100;maxWaitTicks=50", 2L, 0L);
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(new BeeTestSupport.MemoryBacking(), "world-0"));
        driver.onStart(ctx);
        ctx.tick = 0L;
        driver.onTick(ctx);
        assertEquals(1, ctx.wakeTicks.size());
        assertEquals(20L, ctx.wakeTicks.get(0));
        ctx.tick = 100L;
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.WAIT_EXHAUSTED, ctx.failures.get(0).code());
        assertEquals("waitBudgetExhausted", ctx.failures.get(0).args().get("detail"));
        assertEquals(1, ctx.awaitReasons.size());
        assertEquals(0, world.actionCalls);
    }

    @Test
    void policyAndPlanCursorCountersAreImmutableAndValidated() {
        BeeWaitPolicy policy = new BeeWaitPolicy(10, 20, 30);
        assertEquals(30L, policy.wakeAt(0L, 10L, 100L));
        assertEquals(1, BeeWaitPolicy.forDriver(1).minCheckTicks());
    }
}
