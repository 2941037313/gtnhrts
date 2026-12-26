package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.*;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildFieldHandlerTest {
    @Test
    void buildRepairsKnownMissingSiteInOneBoundedReceiptAndReportsPlacedCount() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        CropWorldActions.CellObservation bad = CropExecTestSupport.cell("0:1,64,1").soil(false).water(false).build();
        f.world.cells = List.of(bad);
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 3, 0, 0, 0,
                Map.of(), List.of("r-soil", "r-water"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("", r.code());
        assertEquals("3", r.evidence().get(CropExecEvidence.PLACED));
        assertEquals("field-1", r.evidence().get(CropExecEvidence.FIELD_ID));
        assertEquals("r-soil,r-water", r.evidence().get(CropExecEvidence.RECEIPT_IDS));
        assertEquals(1, f.world.applyCalls);
        assertEquals(1, f.world.inspectCalls);
        assertEquals(0, f.stock.reserveCalls, "build does not touch seed stock");
    }

    @Test
    void alreadySatisfiedFieldCompletesReadOnlyWithoutWorldAction() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("0", r.evidence().get(CropExecEvidence.PLACED));
        assertEquals("already-ok", r.evidence().get(CropExecEvidence.CHECKED));
        assertEquals(0, f.world.applyCalls);
        assertEquals(1, f.world.inspectCalls);
    }

    @Test
    void unknownSiteOrDangerousStandingFails104BeforeAnyAction() {
        CropExecTestSupport.Fixture unknown = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        unknown.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").loaded(false).build());
        InstructionResult u = unknown.run(1L);
        assertEquals(InstructionStatus.FAILED, u.status());
        assertEquals(CropExecDiagnostics.DANGEROUS_SITE, u.code());
        assertEquals(0, unknown.world.applyCalls);

        CropExecTestSupport.Fixture danger = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        danger.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").danger(true).build());
        InstructionResult d = danger.run(1L);
        assertEquals(InstructionStatus.FAILED, d.status());
        assertEquals(CropExecDiagnostics.DANGEROUS_SITE, d.code());
        assertEquals("rts.crops.exec.dangerousSite", d.messageKey());
        assertEquals(0, danger.world.applyCalls);

        CropExecTestSupport.Fixture noStand = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        noStand.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").standing(false).build());
        assertEquals(CropExecDiagnostics.DANGEROUS_SITE, noStand.run(1L).code());
        assertEquals(0, noStand.world.applyCalls);
    }

    @Test
    void unplannedBuildingDisplayAndOtherTaskOwnedCellsAreNeverTouched101() {
        CropExecTestSupport.Fixture building = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        building.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").building(true).build());
        InstructionResult b = building.run(1L);
        assertEquals(InstructionStatus.FAILED, b.status());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, b.code());
        assertEquals(0, building.world.applyCalls);

        CropExecTestSupport.Fixture display = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        display.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").displayCrop(true).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, display.run(1L).code());
        assertEquals(0, display.world.applyCalls);

        CropExecTestSupport.Fixture other = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        other.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").other(true).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, other.run(1L).code());
        assertEquals(0, other.world.applyCalls);

        CropExecTestSupport.Fixture outside = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        outside.world.planned = false;
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, outside.run(1L).code());
        assertEquals(0, outside.world.applyCalls);
    }

    @Test
    void worldRejectedMaterialShortageReturns103AndNoConfirmedPlaced() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        f.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").soil(false).build());
        f.world.receipt = CropWorldActions.ActionReceipt.rejected("material-shortage");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.FAILED, r.status());
        assertEquals(CropExecDiagnostics.MATERIAL_UNAVAILABLE, r.code());
        assertEquals("0", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(0, r.evidence().containsKey(CropExecEvidence.PLACED) ? Integer.parseInt(
                r.evidence().get(CropExecEvidence.PLACED)) : 0);
        assertEquals(1, f.world.applyCalls);
    }

    @Test
    void partialAndUnconfirmedAndExceptionNeverBecomeSuccessOrReplay() {
        CropExecTestSupport.Fixture partial = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        partial.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").soil(false).build());
        partial.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.PARTIAL, 2, 1, 0, 0,
                Map.of(), List.of("r-partial"), -1, "");
        InstructionResult p = partial.run(1L);
        assertEquals(InstructionStatus.PARTIAL, p.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, p.code());
        assertEquals("2", p.evidence().get(CropExecEvidence.PLACED));
        assertEquals("1", p.evidence().get(CropExecEvidence.LOST_AMOUNT));

        CropExecTestSupport.Fixture unconfirmed = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        unconfirmed.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").soil(false).build());
        unconfirmed.world.receipt = CropWorldActions.ActionReceipt.unconfirmed("lost-ack", List.of("r-unknown"));
        InstructionResult u = unconfirmed.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, u.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, u.code());
        assertEquals("0", u.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        InstructionResult again = unconfirmed.handler.tick(unconfirmed.ctx);
        assertEquals(InstructionStatus.UNCERTAIN, again.status());
        assertEquals(1, unconfirmed.world.applyCalls, "uncertain physical action is never replayed");

        CropExecTestSupport.Fixture thrown = new CropExecTestSupport.Fixture(CropExecKinds.BUILD_FIELD);
        thrown.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").soil(false).build());
        thrown.world.throwApply = true;
        InstructionResult e = thrown.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, e.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, e.code());
        assertFalse(e.toString().contains("secret-port-error"));
        assertEquals(1, thrown.world.applyCalls);
    }
}

/** Shared production-level neutral fixture; all real behavior is exercised through public APIs. */
final class CropExecTestSupport {
    static final InstructionId IID = InstructionId.parse("00000000-0000-0000-0000-000000000123");
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000124");
    static final WorldPos POS = new WorldPos(0, new com.gtnhrts.rts.api.world.BlockPos(1, 64, 1));
    static final WorldPos ORIGIN = new WorldPos(0, new com.gtnhrts.rts.api.world.BlockPos(0, 64, 0));
    static CellBuilder cell(String encoded) {
        return new CellBuilder(CropExecArgs.parse("crops.plant", Map.of("fieldId", "field-1", "pos", encoded,
                "seedToken", "seed", "expectedSpecies", "test:tomato")));
    }
    static final class CellBuilder {
        private final WorldPos pos;
        private CropSpeciesId species = CropTestFixtures.sp("tomato");
        private boolean loaded = true, planned = true, soil = true, water = true, light = true, key = true,
                obstruction, danger, standing = true, reach = true, building, occupied, plant, mature, alive,
                parent, display;
        CellBuilder(CropExecArgs a) { pos = a.pos(); }
        CellBuilder loaded(boolean v) { loaded = v; return this; }
        CellBuilder soil(boolean v) { soil = v; return this; }
        CellBuilder water(boolean v) { water = v; return this; }
        CellBuilder light(boolean v) { light = v; return this; }
        CellBuilder key(boolean v) { key = v; return this; }
        CellBuilder obstruction(boolean v) { obstruction = v; return this; }
        CellBuilder danger(boolean v) { danger = v; return this; }
        CellBuilder standing(boolean v) { standing = v; return this; }
        CellBuilder reach(boolean v) { reach = v; return this; }
        CellBuilder building(boolean v) { building = v; return this; }
        CellBuilder other(boolean v) { occupied = v; return this; }
        CellBuilder plant(boolean present, boolean isMature, boolean isAlive, boolean isParent, boolean isDisplay,
                CropSpeciesId id) {
            plant = present; mature = isMature; alive = isAlive; parent = isParent; display = isDisplay;
            if (id != null) species = id;
            return this;
        }
        CellBuilder displayCrop(boolean v) { display = v; return this; }
        CellBuilder species(CropSpeciesId id) { species = id; return this; }
        CropWorldActions.CellObservation build() {
            return new CropWorldActions.CellObservation(pos, species, loaded, planned, soil, water, light, key,
                    obstruction, danger, standing, reach, building, occupied, plant, mature, alive, parent, display);
        }
    }
    static final class World implements CropWorldActions {
        String fieldId = "field-1";
        boolean planned = true, loaded = true, throwApply;
        List<CellObservation> cells = List.of(cell("0:1,64,1").build());
        ToolDurabilityGuard.ToolState tool = ToolDurabilityGuard.ToolState.none();
        int plannedParents, inspectCalls, applyCalls;
        ActionReceipt receipt = new ActionReceipt(Status.CONFIRMED, 1, 0, 0, 0, Map.of(), List.of("r-world"), -1, "");
        CropExecArgs lastArgs;
        public FieldInspection inspect(String instructionId, CropExecArgs args, long tick) {
            inspectCalls++;
            return new FieldInspection(fieldId, planned, loaded, cells, tool, plannedParents, 7L, tick);
        }
        public ActionReceipt apply(String instructionId, String operationId, CropExecArgs args, long tick) {
            applyCalls++; lastArgs = args;
            if (throwApply) throw new IllegalStateException("secret-port-error");
            return receipt;
        }
    }
    static final class Stock implements CropStockActions {
        ItemKey token;
        boolean known = true;
        int available = 10, reservedByOthers, reservedByThis, keep = 1;
        int inspectCalls, reserveCalls, settleCalls, lastConsumed = -1, lastReserved = -1;
        boolean confirmReserve = true, confirmSettle = true;
        final Map<String, Integer> reservations = new LinkedHashMap<>();
        Stock(ItemKey token) { this.token = token; }
        public StockObservation inspect(ItemKey token) {
            inspectCalls++;
            return new StockObservation(token, known, available, reservedByOthers, reservedByThis, keep);
        }
        public Reservation reserveExact(String instructionId, String reservationId, ItemKey token, int amount) {
            reserveCalls++;
            int usable = Math.max(0, available - reservedByOthers - reservedByThis);
            if (!confirmReserve || !known || amount <= 0 || usable < amount) {
                return new Reservation(false, 0, usable, List.of(), "reserve-failed");
            }
            reservations.put(reservationId, amount);
            reservedByThis += amount;
            return new Reservation(true, amount, usable - amount, List.of("r-reserve"), "confirmed");
        }
        public Settlement settle(String instructionId, String reservationId, ItemKey token, int consumed,
                int reserved) {
            settleCalls++; lastConsumed = consumed; lastReserved = reserved;
            Integer held = reservations.get(reservationId);
            if (!confirmSettle || held == null || held != reserved || consumed < 0 || consumed > reserved) {
                return new Settlement(false, 0, 0, Math.max(0, reserved), List.of(), "settle-failed");
            }
            reservations.remove(reservationId);
            int released = reserved - consumed;
            reservedByThis = Math.max(0, reservedByThis - reserved);
            available = Math.max(0, available - consumed);
            return new Settlement(true, consumed, released, available, List.of("r-settle"), "confirmed");
        }
    }
    static final class Context implements InstructionContext, RtsServices {
        long tick = 1L;
        boolean cancel;
        final Map<Class<?>, Object> services = new LinkedHashMap<>();
        final Map<Class<?>, Object> states = new LinkedHashMap<>();
        public InstructionId instructionId() { return IID; }
        public TaskId taskId() { return TASK; }
        public long tick() { return tick; }
        public boolean cancelRequested() { return cancel; }
        public RtsServices services() { return this; }
        public void reportProgress(InstructionProgress p) { }
        @SuppressWarnings("unchecked") public <T> T state(Class<T> type) { return (T) states.get(type); }
        public void state(Object value) { states.put(value.getClass(), value); }
        @SuppressWarnings("unchecked") public <T> Optional<T> find(Class<T> type) {
            Object value = services.get(type);
            return type.isInstance(value) ? Optional.of((T) value) : Optional.empty();
        }
        public <T> T require(Class<T> type) { return find(type).orElseThrow(); }
        public boolean has(Class<?> type) { return services.containsKey(type); }
    }
    static final class Fixture {
        final CropSpecies species;
        final CropCatalog catalog;
        final World world = new World();
        final Stock stock;
        final Context ctx = new Context();
        final CropExecHandler handler;
        Fixture(String kind) {
            species = CropTestFixtures.species("tomato", CropTestFixtures.simpleRequirement());
            catalog = CropCatalog.build(List.of(CropDataSource.Snapshot.ready("test", "v1", List.of(species),
                    List.of(), List.of())));
            stock = new Stock(species.seedKeys().iterator().next());
            ctx.services.put(CropCatalog.class, catalog);
            ctx.services.put(CropWorldActions.class, world);
            ctx.services.put(CropStockActions.class, stock);
            handler = new CropExecHandler(kind);
        }
        String seedToken() { return species.seedKeys().iterator().next().canonical(); }
        Instruction instruction(String kind) {
            LinkedHashMap<String, String> args = new LinkedHashMap<>();
            args.put("fieldId", "field-1");
            switch (kind) {
                case CropExecKinds.BUILD_FIELD -> {
                    args.put("origin", "0:0,64,0"); args.put("radius", "1"); args.put("requirementSet", "req");
                }
                case CropExecKinds.PLANT -> {
                    args.put("pos", "0:1,64,1"); args.put("seedToken", seedToken());
                    args.put("expectedSpecies", "test:tomato");
                }
                case CropExecKinds.HARVEST -> {
                    args.put("pos", "0:1,64,1"); args.put("expectedSpecies", "test:tomato");
                    args.put("collectTo", "chest:0");
                }
                case CropExecKinds.REPLENISH_PARENT -> {
                    args.put("pos", "0:1,64,1"); args.put("seedToken", seedToken());
                    args.put("expectedSpecies", "test:tomato"); args.put("parentSlot", "0");
                }
                case CropExecKinds.CLEAR -> {
                    args.put("pos", "0:1,64,1"); args.put("reason", "replant"); args.put("allowShovel", "true");
                }
                default -> throw new IllegalArgumentException(kind);
            }
            return new Instruction(IID, TASK, kind, args, InstructionPolicy.world(100, true));
        }
        InstructionResult run(long tick) {
            ctx.tick = tick;
            InstructionResult r = handler.begin(ctx, instruction(handler.kind()));
            if (!r.status().isTerminal()) r = handler.tick(ctx);
            return r;
        }
    }
}
