package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.BeeTestSupport;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.FakeBeeWorld;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class ProbabilityNoPromiseTest {
    private static BeeCatalog certainCatalog() {
        return new BeeCatalog(List.of(BeeTestSupport.A, BeeTestSupport.B, BeeTestSupport.C),
                List.of(BeeTestSupport.rule(BeeTestSupport.A, BeeTestSupport.B, BeeTestSupport.C, 1.0d)),
                List.of(), Map.of("test", "v1"));
    }

    @Test
    void certainChanceStillWaitsForObservedQueenAndStopsAtBudgetInsteadOfClaimingSuccess() {
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p1"),
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p2"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d1"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d2")), List.of()))
                .hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        world.catalog = certainCatalog();
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(backing, "world-0"));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;targetKind=QUEEN;maxRounds=1;maxWaitTicks=100", 10L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.failures.isEmpty());
        driver.onTick(ctx);
        assertEquals(1, world.actions.size());
        assertEquals(BeeTaskDriver.ActionKind.PROVISION_BEE, world.actions.get(0).kind());
        assertEquals(BeeUnitKind.PRINCESS, world.actions.get(0).unit().kind());
        driver.onTick(ctx);
        assertEquals(2, world.actions.size());
        assertEquals(BeeUnitKind.DRONE, world.actions.get(1).unit().kind());
        assertEquals(1, ctx.wakeTicks.size());
        assertFalse(ctx.completed);
        assertEquals(BeeRunState.Phase.WAITING, driver.state().phase());
        assertTrue(world.hive("h1").units().stream().noneMatch(unit -> unit.species() != null
                && unit.species().equals(BeeTestSupport.C)));
        ctx.tick = ctx.wakeTicks.get(0);
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.WAIT_EXHAUSTED, ctx.failures.get(0).code());
        assertEquals("roundsExhausted", ctx.failures.get(0).args().get("detail"));
        assertFalse(ctx.completed);
        assertEquals(2, world.actions.size(), "certain chance never causes extra parents or repeated placement");
        assertEquals(BeeRunState.Phase.FAILED, driver.state().phase());
    }

    @Test
    void completionOccursOnlyAfterObservedTargetQueenAppears() {
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p1"),
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p2"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d1"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d2")), List.of()))
                .hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        world.catalog = certainCatalog();
        BeeTaskDriver driver = new BeeTaskDriver(world, world,
                new BeeInspectionStore(new BeeTestSupport.MemoryBacking(), "world-0"));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;targetKind=QUEEN;maxRounds=3;maxWaitTicks=100", 11L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        driver.onTick(ctx);
        assertFalse(ctx.completed);
        long wake = ctx.wakeTicks.get(0);
        BeeUnit result = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "observed-c-queen");
        world.setQueen("h1", result, wake);
        ctx.tick = wake;
        driver.onTick(ctx);
        assertTrue(ctx.completed);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(2, world.actions.size());
        assertEquals(BeeRunState.Phase.COMPLETE, driver.state().phase());
        assertEquals(1, ctx.progress.stream().filter(p -> p.detailKey().equals("rts.bees.driver.progress.complete")).count());
    }

    @Test
    void unobservedProductNeverCollectedEvenIfHiveWouldProduceAtHighChance() {
        BeeUnit queen = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "existing-queen");
        BeeHiveModel producingCycle = BeeHiveModel.observe(BeeTestSupport.POS1, BeeHiveKind.APIARY, List.of(), queen,
                List.of(), List.of(), List.of(), List.of(), 0L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.of(List.of(), List.of())).hive("h1", producingCycle);
        BeeTaskDriver driver = new BeeTaskDriver(world, world,
                new BeeInspectionStore(new BeeTestSupport.MemoryBacking(), "world-0"));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=100;maxRounds=1;maxWaitTicks=100", 12L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        assertEquals(1, ctx.wakeTicks.size());
        assertEquals(0, world.actions.size(), "cycle is never predicted from tick, chance or expected output");
        assertEquals(0, driver.state().collected());
        ctx.tick = ctx.wakeTicks.get(0);
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.WAIT_EXHAUSTED, ctx.failures.get(0).code());
        assertFalse(ctx.completed);
        assertEquals(0, world.actions.size());
        assertTrue(ctx.progress.stream().noneMatch(p -> p.done() > 0));
    }
}
