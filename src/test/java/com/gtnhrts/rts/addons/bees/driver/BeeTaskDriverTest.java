package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.model.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.driver.data.BeeRunCodec;
import com.gtnhrts.rts.addons.bees.driver.data.BeeRunRecord;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import java.util.List;
import org.junit.jupiter.api.Test;

final class BeeTaskDriverTest {
    private static BeeTaskDriver driver(FakeBeeWorld world, BeeTestSupport.MemoryBacking backing) {
        return new BeeTaskDriver(world, world, new BeeInspectionStore(backing, "world-0"));
    }

    private static BeeStock parents(int copies) {
        List<BeeUnit> units = new java.util.ArrayList<>();
        for (int i = 0; i < copies; i++) {
            units.add(BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p" + i));
            units.add(BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d" + i));
        }
        return BeeStock.of(units, List.of());
    }

    @Test
    void checkModeReadsConfiguredHivesInStableCoordinateOrderAndNeverActs() {
        FakeBeeWorld world = new FakeBeeWorld()
                .stock(BeeStock.of(List.of(BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "seed")), List.of()))
                .hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS2))
                .hive("h2", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver driver = driver(world, backing);
        String hives = BeeTestSupport.hiveParam("h1", BeeTestSupport.POS2) + ","
                + BeeTestSupport.hiveParam("h2", BeeTestSupport.POS1);
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context("mode=CHECK;hives=" + hives, 30L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.completed);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(0, world.actionCalls);
        assertTrue(ctx.instructions.isEmpty());
        assertEquals(List.of("h2", "h1"), driver.state().inspections().stream()
                .map(BeeHiveInspector.HiveInspection::hiveId).toList());
        assertTrue(driver.state().inspections().stream().allMatch(i -> i.conclusion() == BeeHiveInspector.Conclusion.READY_BREED));
        String raw = backing.data.get("modules/bees/world-0/runs/" + ctx.taskId().canonical());
        assertNotNull(raw);
        BeeRunRecord saved = BeeRunCodec.decode(raw);
        assertEquals(BeeRunState.Phase.COMPLETE.name(), saved.phase());
        assertEquals(2, saved.checks().size());
        assertEquals("h2", saved.checks().get(0).hiveId());
        driver.onTick(ctx);
        assertEquals(0, world.actionCalls);
        assertEquals(1, backing.data.size());
    }

    @Test
    void collectUsesObservedProductsAcrossHivesByCoordinateAndConfirmsEachReceipt() {
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(3), 0L))
                .hive("h2", BeeTestSupport.productHive(BeeTestSupport.POS2, BeeTestSupport.product(5), 0L));
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver driver = driver(world, backing);
        String hives = BeeTestSupport.hiveParam("h2", BeeTestSupport.POS2) + ","
                + BeeTestSupport.hiveParam("h1", BeeTestSupport.POS1);
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=" + hives + ";productKey=" + BeeTestSupport.productKey() + ";count=8;maxRounds=2;maxWaitTicks=100", 31L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.failures.isEmpty());
        driver.onTick(ctx);
        assertEquals(1, world.actions.size());
        assertEquals("h1", world.actions.get(0).hiveId());
        assertEquals(3, world.actions.get(0).amount());
        assertEquals(3, driver.state().collected());
        assertFalse(ctx.completed);
        driver.onTick(ctx);
        assertEquals(2, world.actions.size());
        assertEquals("h2", world.actions.get(1).hiveId());
        assertEquals(5, world.actions.get(1).amount());
        assertTrue(ctx.completed);
        assertEquals(8, driver.state().collected());
        assertTrue(ctx.awaitReasons.isEmpty());
        assertTrue(ctx.progress.stream().anyMatch(p -> p.done() == 8 && p.total() == 8
                && p.detailKey().equals("rts.bees.driver.progress.collect")));
        assertTrue(ctx.progress.stream().anyMatch(p -> p.done() == 1 && p.total() == 1
                && p.detailKey().equals("rts.bees.driver.progress.complete")));
        BeeRunRecord saved = BeeRunCodec.decode(backing.data.get("modules/bees/world-0/runs/" + ctx.taskId().canonical()));
        assertEquals(8, saved.collected());
        assertEquals(BeeRunState.Phase.COMPLETE.name(), saved.phase());
        assertEquals(0, saved.lastCode().length());
        // No TaskService instruction was issued directly: only the neutral port is this package's seam.
        assertTrue(ctx.instructions.isEmpty());
    }

    @Test
    void partialReceiptCountsOnlyConfirmedAmountAndNextFreshObservationUsesNewAction() {
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(5), 0L));
        world.maxCollectConfirm = 2;
        BeeTaskDriver driver = driver(world, new BeeTestSupport.MemoryBacking());
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=3;maxRounds=1;maxWaitTicks=100", 32L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        assertEquals(2, driver.state().collected());
        assertFalse(ctx.completed);
        assertEquals(1, world.actions.size());
        assertEquals(3, world.actions.get(0).amount());
        ctx.tick = 1L;
        driver.onTick(ctx);
        assertTrue(ctx.completed);
        assertEquals(3, driver.state().collected());
        assertEquals(2, world.actions.size());
        assertEquals(1, world.actions.get(1).amount());
        assertTrue(world.readCalls >= 5);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(1L, driver.state().lastTick());
    }

    @Test
    void uncertainOrMismatchedReceiptNeverCompletesAndNeverReplaysAutomatically() {
        FakeBeeWorld uncertain = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(3), 0L));
        uncertain.forcedReceipt = new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.UNCERTAIN, 0, "uncertain");
        BeeTaskDriver first = driver(uncertain, new BeeTestSupport.MemoryBacking());
        BeeTestSupport.FakeTaskContext c1 = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=3;maxRounds=1", 33L, 0L);
        first.onStart(c1);
        first.onTick(c1);
        assertEquals(1, c1.failures.size());
        assertEquals(BeeDriverDiagnostics.RESUMED_UNCERTAIN, c1.failures.get(0).code());
        assertEquals("receiptUncertain", c1.failures.get(0).args().get("detail"));
        assertFalse(c1.completed);
        assertEquals(0, first.state().collected());
        first.onTick(c1);
        assertEquals(1, uncertain.actionCalls, "UNCERTAIN is never retried");

        FakeBeeWorld noChange = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(3), 0L));
        noChange.applyMutations = false;
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver second = driver(noChange, backing);
        BeeTestSupport.FakeTaskContext c2 = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=3;maxRounds=1", 34L, 0L);
        second.onStart(c2);
        second.onTick(c2);
        assertEquals(1, c2.failures.size());
        assertEquals(BeeDriverDiagnostics.FIELD_CONFLICT, c2.failures.get(0).code());
        assertEquals("readbackMismatch", c2.failures.get(0).args().get("detail"));
        assertFalse(c2.completed);
        assertEquals(0, second.state().collected());
        second.onTick(c2);
        assertEquals(1, noChange.actionCalls);
        BeeRunRecord saved = BeeRunCodec.decode(backing.data.get("modules/bees/world-0/runs/" + c2.taskId().canonical()));
        assertEquals(0, saved.collected());
        assertEquals(BeeDriverDiagnostics.FIELD_CONFLICT, saved.lastCode());
    }

    @Test
    void breedPlacesOnlyFromActualStockThenWaitsForObservedTargetQueen() {
        FakeBeeWorld world = new FakeBeeWorld().stock(parents(2)).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver driver = driver(world, backing);
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;targetKind=QUEEN;maxRounds=2;maxWaitTicks=100", 35L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(0, world.actionCalls);
        driver.onTick(ctx);
        assertEquals(1, world.actions.size());
        assertEquals(BeeTaskDriver.ActionKind.PROVISION_BEE, world.actions.get(0).kind());
        assertEquals(BeeUnitKind.PRINCESS, world.actions.get(0).unit().kind());
        assertEquals(BeeTestSupport.A, world.actions.get(0).unit().species());
        assertEquals(BeeRunState.Phase.PLACED_PRINCESS, driver.state().phase());
        assertEquals(3, world.stock.units().size());
        driver.onTick(ctx);
        assertEquals(2, world.actions.size());
        assertEquals(BeeUnitKind.DRONE, world.actions.get(1).unit().kind());
        assertEquals(BeeTestSupport.B, world.actions.get(1).unit().species());
        assertEquals(BeeRunState.Phase.WAITING, driver.state().phase());
        assertEquals(1, ctx.wakeTicks.size());
        assertEquals("rts.bees.driver.wait.breed", ctx.awaitReasons.get(0));
        assertEquals(2, world.hive("h1").units().size());
        assertEquals(2, world.stock.units().size());
        assertFalse(ctx.completed);

        long wake = ctx.wakeTicks.get(0);
        assertEquals(20L, wake);
        world.setQueen("h1", BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "queen-result"), wake);
        ctx.tick = wake;
        driver.onTick(ctx);
        assertTrue(ctx.completed);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(2, world.actions.size(), "observed goal needs no extra action");
        assertEquals(BeeRunState.Phase.COMPLETE, driver.state().phase());
        BeeRunRecord saved = BeeRunCodec.decode(backing.data.get("modules/bees/world-0/runs/" + ctx.taskId().canonical()));
        assertEquals(BeeRunState.Phase.COMPLETE.name(), saved.phase());
        assertEquals(1, saved.rounds());
        assertTrue(saved.checks().stream().anyMatch(c -> c.loaded() && c.units() == 1));
    }

    @Test
    void occupiedOrPartiallyVisibleHivesNeverGetActionsAndMixedReadableHivesContinue() {
        FakeBeeWorld occupied = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(3), 0L))
                .occupied("h1", true);
        BeeTaskDriver driver = driver(occupied, new BeeTestSupport.MemoryBacking());
        BeeTestSupport.FakeTaskContext c1 = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=3", 36L, 0L);
        driver.onStart(c1);
        driver.onTick(c1);
        assertEquals(BeeDriverDiagnostics.FIELD_CONFLICT, c1.failures.get(0).code());
        assertEquals("hiveOccupied", c1.failures.get(0).args().get("detail"));
        assertEquals(0, occupied.actionCalls);
        assertFalse(c1.completed);

        FakeBeeWorld mixed = new FakeBeeWorld().stock(BeeStock.empty())
                .hive("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(2), 0L));
        String hives = BeeTestSupport.hiveParam("h1", BeeTestSupport.POS1) + ","
                + BeeTestSupport.hiveParam("h2", BeeTestSupport.POS2);
        BeeTaskDriver second = driver(mixed, new BeeTestSupport.MemoryBacking());
        BeeTestSupport.FakeTaskContext c2 = BeeTestSupport.context(
                "mode=COLLECT;hives=" + hives + ";productKey=" + BeeTestSupport.productKey() + ";count=2", 37L, 0L);
        second.onStart(c2);
        assertTrue(c2.failures.isEmpty());
        assertEquals(2, second.state().inspections().size());
        assertEquals(BeeHiveInspector.Conclusion.UNKNOWN, second.state().inspections().get(1).conclusion());
        second.onTick(c2);
        assertTrue(c2.completed);
        assertEquals(1, mixed.actionCalls);
        assertEquals("h1", mixed.actions.get(0).hiveId());
    }

    @Test
    void invalidParametersMissingHivesAndStaleSnapshotsFailClosedBeforeActions() {
        FakeBeeWorld world = new FakeBeeWorld();
        String[] invalid = {
                "mode=BREED;hives=HIVES",
                "mode=COLLECT;hives=HIVES",
                "mode=CHECK;hives=HIVES;productKey=" + BeeTestSupport.productKey(),
                "mode=FLY;hives=HIVES",
                "mode=CHECK;hives=HIVES;unknown=1",
                "mode=CHECK;hives=h1@bad",
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=0",
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;keepLastPrincess=-1",
                "mode=CHECK"
        };
        long id = 40L;
        for (String raw : invalid) {
            BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(raw, id++, 0L);
            BeeTaskDriver driver = driver(world, new BeeTestSupport.MemoryBacking());
            driver.onStart(ctx);
            assertEquals(1, ctx.failures.size(), raw);
            assertEquals(BeeDriverDiagnostics.PARAMS_INVALID, ctx.failures.get(0).code(), raw);
            assertEquals("paramsInvalid", ctx.failures.get(0).args().get("detail"));
            assertEquals(0, ctx.instructions.size());
        }
        assertEquals(0, world.readCalls);
        assertEquals(0, world.actionCalls);

        FakeBeeWorld missing = new FakeBeeWorld();
        BeeTestSupport.FakeTaskContext absent = BeeTestSupport.context("mode=CHECK;hives=HIVES", 50L, 0L);
        BeeTestSupport.MemoryBacking missingBacking = new BeeTestSupport.MemoryBacking();
        driver(missing, missingBacking).onStart(absent);
        assertEquals(1, absent.failures.size());
        assertEquals(BeeDriverDiagnostics.HIVE_UNAVAILABLE, absent.failures.get(0).code());
        assertEquals("hivesUnavailable", absent.failures.get(0).args().get("detail"));
        assertEquals(1, missing.readCalls);
        assertEquals(0, missing.actionCalls);
        assertTrue(missingBacking.data.isEmpty());

        FakeBeeWorld stale = new FakeBeeWorld().stock(parents(2)).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        stale.tickOffset = 1;
        BeeTestSupport.FakeTaskContext staleCtx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC", 51L, 0L);
        driver(stale, new BeeTestSupport.MemoryBacking()).onStart(staleCtx);
        assertEquals(BeeDriverDiagnostics.HIVE_UNAVAILABLE, staleCtx.failures.get(0).code());
        assertEquals("startRead", staleCtx.failures.get(0).args().get("detail"));
        assertEquals(0, stale.actionCalls);
    }

    static final class BeeTestSupport {
    static final BeeSpeciesId A = BeeSpeciesId.of("forestry", "speciesA");
    static final BeeSpeciesId B = BeeSpeciesId.of("forestry", "speciesB");
    static final BeeSpeciesId C = BeeSpeciesId.of("forestry", "speciesC");
    static final WorldPos POS1 = new WorldPos(0, new BlockPos(10, 64, 20));
    static final WorldPos POS2 = new WorldPos(0, new BlockPos(12, 64, 20));

    private BeeTestSupport() { }

    static BeeEvidence evidence(long tick) { return BeeEvidence.observed("test", "v1", tick, Confidence.OBSERVED, ""); }

    static BeeUnit unit(BeeSpeciesId species, BeeUnitKind kind, String token) {
        return BeeUnit.identified(ItemKey.of("test:bee", 0, token), species, kind, BeeGenome.empty(), evidence(10L));
    }

    static BeeMutationRule rule(BeeSpeciesId a, BeeSpeciesId b, BeeSpeciesId child, Double chance) {
        return new BeeMutationRule(a, b, child, List.of(), chance, "test", "v1");
    }

    static BeeCatalog catalog() {
        return new BeeCatalog(List.of(A, B, C), List.of(rule(A, B, C, 0.37d)), List.of(), Map.of("test", "v1"));
    }

    static ItemKey productItem() { return ItemKey.of("test:comb", 0, ""); }
    static String productKey() { return productItem().canonical(); }
    static ResourceAmount product(long amount) { return ResourceAmount.items(productItem(), amount); }

    static BeeHiveModel emptyHive(WorldPos pos) { return emptyHive(pos, 1L); }

    static BeeHiveModel emptyHive(WorldPos pos, long tick) {
        return BeeHiveModel.observe(pos, BeeHiveKind.APIARY, List.of(), null, List.of(), List.of(), List.of(), List.of(),
                tick, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
    }

    static BeeHiveModel productHive(WorldPos pos, ResourceAmount product, long tick) {
        List<BeeHiveSlot> slots = new ArrayList<>();
        if (product != null && product.amount() > 0)
            slots.add(BeeHiveSlot.item(BeeHiveSlot.Role.PRODUCT, 0, (ItemKey) product.key(), product.amount()));
        slots.add(BeeHiveSlot.empty(BeeHiveSlot.Role.PRODUCT, 1));
        List<ResourceAmount> products = product == null || product.amount() <= 0 ? List.of() : List.of(product);
        return BeeHiveModel.observe(pos, BeeHiveKind.APIARY, slots, null, List.of(), List.of(), products, List.of(),
                tick, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
    }

    static BeeHiveModel hiveWith(BeeUnit princess, BeeUnit drone, List<ResourceAmount> products, long tick) {
        List<BeeHiveSlot> slots = new ArrayList<>();
        if (!products.isEmpty()) {
            slots.add(BeeHiveSlot.item(BeeHiveSlot.Role.PRODUCT, 0, (ItemKey) products.get(0).key(), products.get(0).amount()));
            slots.add(BeeHiveSlot.empty(BeeHiveSlot.Role.PRODUCT, 1));
        }
        return BeeHiveModel.observe(POS1, BeeHiveKind.APIARY, slots, null,
                princess == null ? List.of() : List.of(princess), drone == null ? List.of() : List.of(drone),
                products, List.of(), tick, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
    }

    static BeeHiveModel withQueen(BeeHiveModel old, BeeUnit queen, long tick) {
        return BeeHiveModel.observe(old.pos(), old.kind(), old.slots(), queen, List.of(), List.of(), old.products(),
                old.conditions(), tick, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
    }

    static Map<String, String> params(String... pairs) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }

    static String hiveParam(String id, WorldPos pos) {
        return id + "@" + pos.dimension() + ":" + pos.pos().x() + "," + pos.pos().y() + "," + pos.pos().z();
    }

    static FakeTaskContext context(String params, long runId, long tick) {
        String hive = hiveParam("h1", POS1);
        String raw = params.replace("HIVES", hive);
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : raw.split(";")) if (!pair.isEmpty()) {
            int eq = pair.indexOf('=');
            map.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        TaskSpec spec = new TaskSpec(TaskKind.of("bees.run"), "rts.bees.task.run", null, map);
        return new FakeTaskContext(new TaskId(new UUID(0, runId)), spec, tick);
    }

    static final class MemoryBacking implements BeeInspectionStore.Backing {
        final Map<String, String> data = new LinkedHashMap<>();
        boolean fail;
        @Override public Optional<String> load(String namespace, String name) {
            if (fail) throw new IllegalStateException("fixture-secret-storage");
            return Optional.ofNullable(data.get(namespace + "/" + name));
        }
        @Override public void save(String namespace, String name, String payload, String expectedRaw) {
            if (fail) throw new IllegalStateException("fixture-secret-storage");
            String key = namespace + "/" + name;
            String current = data.get(key);
            if (!java.util.Objects.equals(current, expectedRaw)) throw new ConflictException();
            data.put(key, payload);
        }
    }

    static final class FakeTaskContext implements TaskContext {
        final TaskId id;
        final TaskSpec spec;
        long tick;
        final List<TaskProgress> progress = new ArrayList<>();
        final List<TaskFailure> failures = new ArrayList<>();
        final List<Instruction> instructions = new ArrayList<>();
        final List<String> awaitReasons = new ArrayList<>();
        final List<Long> wakeTicks = new ArrayList<>();
        boolean completed, wakeCalled;
        int sequence;

        FakeTaskContext(TaskId id, TaskSpec spec, long tick) { this.id = id; this.spec = spec; this.tick = tick; }
        @Override public TaskId taskId() { return id; }
        @Override public TaskSpec spec() { return spec; }
        @Override public TaskView view() { return null; }
        @Override public long tick() { return tick; }
        @Override public RtsServices services() { return null; }
        @Override public InstructionId newInstructionId() { return InstructionId.of(new UUID(1, ++sequence)); }
        @Override public boolean requestInstruction(Instruction instruction) { instructions.add(instruction); return true; }
        @Override public void reportProgress(TaskProgress p) { progress.add(p); }
        @Override public void await(String reasonKey, long wakeAtTick) { awaitReasons.add(reasonKey); wakeTicks.add(wakeAtTick); }
        @Override public void wake() { wakeCalled = true; }
        @Override public void complete() { completed = true; }
        @Override public void fail(TaskFailure f) { failures.add(f); }
    }
}


    /** Headless fake world/action host; it never touches MC, containers, entities or item stacks. */
    static final class FakeBeeWorld implements BeeTaskDriver.WorldReader, BeeTaskDriver.ActionPort {
    BeeCatalog catalog = BeeTestSupport.catalog();
    BeeStock stock = BeeStock.empty();
    final Map<String, BeeHiveModel> hives = new LinkedHashMap<>();
    final Map<String, Boolean> occupied = new LinkedHashMap<>();
    final List<BeeTaskDriver.Action> actions = new ArrayList<>();
    BeeTaskDriver.ActionReceipt forcedReceipt;
    boolean throwOnRead, throwOnAction, applyMutations = true, failReadAfterAction;
    int maxCollectConfirm = Integer.MAX_VALUE;
    int readCalls, actionCalls, tickOffset;
    long lastTick;

    FakeBeeWorld stock(BeeStock value) { stock = value; return this; }
    FakeBeeWorld hive(String id, BeeHiveModel model) { hives.put(id, model); return this; }
    FakeBeeWorld occupied(String id, boolean value) { occupied.put(id, value); return this; }
    BeeHiveModel hive(String id) { return hives.get(id); }

    @Override public BeeTaskDriver.WorldSnapshot read(long tick) {
        readCalls++;
        lastTick = tick;
        if (throwOnRead || failReadAfterAction && actionCalls > 0) throw new IllegalStateException("fixture-secret-world");
        Map<String, BeeTaskDriver.HiveRead> map = new LinkedHashMap<>();
        for (Map.Entry<String, BeeHiveModel> entry : hives.entrySet())
            map.put(entry.getKey(), new BeeTaskDriver.HiveRead(entry.getValue(), Boolean.TRUE.equals(occupied.get(entry.getKey()))));
        return new BeeTaskDriver.WorldSnapshot(tick + tickOffset, catalog, stock, map);
    }

    @Override public BeeTaskDriver.ActionReceipt perform(BeeTaskDriver.Action action, long tick) {
        actions.add(action);
        actionCalls++;
        if (throwOnAction) throw new IllegalStateException("fixture-secret-action");
        if (forcedReceipt != null) return forcedReceipt;
        if (!applyMutations) return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.APPLIED,
                action.kind() == BeeTaskDriver.ActionKind.PROVISION_BEE ? 1 : action.amount(), "noop");
        return action.kind() == BeeTaskDriver.ActionKind.PROVISION_BEE ? provision(action, tick) : collect(action, tick);
    }

    private BeeTaskDriver.ActionReceipt provision(BeeTaskDriver.Action action, long tick) {
        BeeHiveModel model = hives.get(action.hiveId());
        if (model == null || !model.loaded() || !model.actionable() || Boolean.TRUE.equals(occupied.get(action.hiveId())))
            return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.UNAVAILABLE, 0, "hiveUnavailable");
        BeeUnit unit = action.unit();
        List<BeeUnit> units = new ArrayList<>(stock.units());
        int found = -1;
        for (int i = 0; i < units.size(); i++) {
            BeeUnit candidate = units.get(i);
            if (candidate.actionable() && candidate.itemKey().equals(unit.itemKey()) && candidate.kind() == unit.kind()
                    && java.util.Objects.equals(candidate.species(), unit.species())) { found = i; break; }
        }
        if (found < 0) return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.FAILED, 0, "unitNotInStock");
        List<BeeUnit> princesses = new ArrayList<>(model.princesses());
        List<BeeUnit> drones = new ArrayList<>(model.drones());
        if (unit.kind() == BeeUnitKind.PRINCESS) {
            if (!princesses.isEmpty()) return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.FAILED, 0, "princessSlotBusy");
            princesses.add(unit);
        } else if (unit.kind() == BeeUnitKind.DRONE) {
            if (drones.size() >= 2) return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.FAILED, 0, "droneSlotsBusy");
            drones.add(unit);
        } else {
            return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.FAILED, 0, "notPlaceableKind");
        }
        units.remove(found);
        stock = new BeeStock(units, stock.products(), stock.diagnostics());
        hives.put(action.hiveId(), BeeHiveModel.observe(model.pos(), model.kind(), model.slots(), model.queen(),
                princesses, drones, model.products(), model.conditions(), tick, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY));
        return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.APPLIED, 1, "placed");
    }

    private BeeTaskDriver.ActionReceipt collect(BeeTaskDriver.Action action, long tick) {
        BeeHiveModel model = hives.get(action.hiveId());
        if (model == null || !model.loaded() || !model.actionable() || Boolean.TRUE.equals(occupied.get(action.hiveId())))
            return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.UNAVAILABLE, 0, "hiveUnavailable");
        long available = 0L;
        for (ResourceAmount amount : model.products())
            if (amount.key().canonical().equals(action.productKey())) available += amount.amount();
        int confirmed = (int) Math.min(Math.min((long) action.amount(), available), (long) maxCollectConfirm);
        if (confirmed <= 0) return new BeeTaskDriver.ActionReceipt(BeeTaskDriver.ReceiptStatus.FAILED, 0, "noObservedProduct");
        List<ResourceAmount> remaining = new ArrayList<>();
        int leftToTake = confirmed;
        for (ResourceAmount amount : model.products()) {
            if (!amount.key().canonical().equals(action.productKey()) || leftToTake <= 0) { remaining.add(amount); continue; }
            int take = (int) Math.min(leftToTake, amount.amount());
            leftToTake -= take;
            if (amount.amount() > take) remaining.add(new ResourceAmount(amount.key(), amount.amount() - take, amount.unit()));
        }
        List<BeeHiveSlot> slots = new ArrayList<>();
        for (BeeHiveSlot slot : model.slots()) {
            if (slot.isProductRole() && remaining.isEmpty()) slots.add(BeeHiveSlot.empty(slot.role(), slot.index()));
            else slots.add(slot);
        }
        hives.put(action.hiveId(), BeeHiveModel.observe(model.pos(), model.kind(), slots, model.queen(),
                model.princesses(), model.drones(), remaining, model.conditions(), tick, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY));
        return new BeeTaskDriver.ActionReceipt(confirmed == action.amount()
                ? BeeTaskDriver.ReceiptStatus.APPLIED : BeeTaskDriver.ReceiptStatus.PARTIAL, confirmed, "collected");
    }

    void setQueen(String hiveId, BeeUnit queen, long tick) {
        hives.put(hiveId, BeeTestSupport.withQueen(hives.get(hiveId), queen, tick));
    }
    }
}
