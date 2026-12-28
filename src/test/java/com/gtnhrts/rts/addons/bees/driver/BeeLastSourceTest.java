package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.BeeTestSupport;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.FakeBeeWorld;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import java.util.List;
import org.junit.jupiter.api.Test;

final class BeeLastSourceTest {
    private static FakeBeeWorld emptyHiveWorld(BeeStock stock) {
        return new FakeBeeWorld().stock(stock).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
    }

    private static BeeTaskDriver driver(FakeBeeWorld world, String scope, BeeReplanPolicy policy) {
        return new BeeTaskDriver(world, world, new BeeInspectionStore(new BeeTestSupport.MemoryBacking(), scope), policy);
    }

    @Test
    void strictPolicyBlocksConsumingLastParentsAndEmits207WithoutAnyAction() {
        FakeBeeWorld world = emptyHiveWorld(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "only-princess"),
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.DRONE, "extra-a-drone"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.PRINCESS, "extra-b-princess"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "only-drone")), List.of()));
        BeeTaskDriver driver = driver(world, "world-0", BeeReplanPolicy.standard());
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=1;maxWaitTicks=100", 20L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.LAST_SOURCE_PROTECTED, ctx.failures.get(0).code());
        assertEquals("lastSourceGuard", ctx.failures.get(0).args().get("detail"));
        assertFalse(ctx.completed);
        assertEquals(0, world.actionCalls);
        assertTrue(world.actions.isEmpty());
        assertEquals(BeeRunState.Phase.FAILED, driver.state().phase());
        assertEquals(0, world.readCalls - 2, "only start and tick reads; no retries");
    }

    @Test
    void twoParentsOfEachKindAreEnoughToKeepProtectedMinimum() {
        FakeBeeWorld world = emptyHiveWorld(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p1"),
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p2"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d1"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d2")), List.of()));
        BeeTaskDriver driver = driver(world, "world-0", BeeReplanPolicy.standard());
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=2;maxWaitTicks=100", 21L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(1, world.actions.size());
        assertEquals(BeeUnitKind.PRINCESS, world.actions.get(0).unit().kind());
        driver.onTick(ctx);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(2, world.actions.size());
        assertEquals(BeeUnitKind.DRONE, world.actions.get(1).unit().kind());
        assertEquals(1, ctx.wakeTicks.size());
        assertEquals(BeeRunState.Phase.WAITING, driver.state().phase());
        assertEquals(2, world.hive("h1").units().size());
        assertEquals(1, world.stock.count(BeeTestSupport.A, BeeUnitKind.PRINCESS));
        assertEquals(1, world.stock.count(BeeTestSupport.B, BeeUnitKind.DRONE));
    }

    @Test
    void explicitAllowUseLastSourcePermitsConfirmButStillNeverUsesFutureOffspringAsParent() {
        FakeBeeWorld world = emptyHiveWorld(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-last"),
                BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-last")), List.of()));
        BeeTaskDriver driver = driver(world, "world-0", BeeReplanPolicy.standard());
        BeeTestSupport.FakeTaskContext denied = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=2;maxWaitTicks=100", 22L, 0L);
        BeeTestSupport.FakeTaskContext allowed = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=2;maxWaitTicks=100;allowUseLastSource=true", 23L, 0L);
        driver.onStart(denied);
        driver.onTick(denied);
        assertEquals(BeeDriverDiagnostics.LAST_SOURCE_PROTECTED, denied.failures.get(0).code());
        assertEquals(0, world.actionCalls);

        driver.onStart(allowed);
        driver.onTick(allowed);
        assertTrue(allowed.failures.isEmpty());
        assertEquals(1, world.actionCalls);
        driver.onTick(allowed);
        assertTrue(allowed.failures.isEmpty());
        assertEquals(2, world.actionCalls);
        assertEquals(0, world.stock.count(BeeTestSupport.A, BeeUnitKind.PRINCESS));
        assertEquals(0, world.stock.count(BeeTestSupport.B, BeeUnitKind.DRONE));
        assertFalse(allowed.completed, "explicit last-source permission never promises mutation success");
    }

    @Test
    void missingRouteOrParentStockNeverCausesAnInventedPlacement() {
        FakeBeeWorld world = emptyHiveWorld(BeeStock.of(List.of(
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "p1"),
                BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "p2")), List.of()));
        BeeTaskDriver driver = driver(world, "world-0", BeeReplanPolicy.standard());
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=1;maxWaitTicks=100", 24L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.NO_ROUTE, ctx.failures.get(0).code());
        assertEquals(0, world.actionCalls);
        assertFalse(ctx.completed);
    }
}
