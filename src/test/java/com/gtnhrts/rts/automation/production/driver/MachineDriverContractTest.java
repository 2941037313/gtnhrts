package com.gtnhrts.rts.automation.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import java.util.*;
import org.junit.jupiter.api.Test;

final class DriverFixture {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    final ScopeId scope = ScopeId.solo("solo");
    PlanStage stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 1, Map.of(STONE, 2),
            Map.of(STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    PlanStage stage2 = new PlanStage(1, "stage-1", new RecipeId("minecraft:stone"), 1, Map.of(STONE, 2),
            Map.of(STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    boolean twoStages, perStageStations;
    void preferStation() {
        stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 1, Map.of(STONE, 2),
                Map.of(STONE, 5), Map.of(), List.of(), 0, Optional.of(new StationId("preferred-station")), Set.of(), Set.of());
    }
    final PlanPolicy policy = new PlanPolicy(PlanMode.AUTO, Map.of(), false, false, false, List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID), "v1");
    final PlanRequest request;
    int planSeq; final List<String> calls = new ArrayList<>(); final List<String> evidence = new ArrayList<>();
    PlanStatus previewStatus = PlanStatus.READY, submitStatus = PlanStatus.READY;
    boolean combineSubmitSameId;
    long clock = 1L;
    final class Plans implements PlanService {
        public Plan preview(PlanRequest req) { calls.add("preview"); int n = ++planSeq; return plan(new PlanId("preview-" + n), n, previewStatus, stage); }
        public Plan submit(PlanRequest latest, PlanId previewId) { calls.add("submit"); int n = combineSubmitSameId ? planSeq : planSeq + 1L > Integer.MAX_VALUE ? planSeq : planSeq; return plan(new PlanId("submit-" + n + "-" + latest.requestId().value()), n, submitStatus, stage); }
        public PlanStatus status(PlanId id) { return submitStatus; }
        public void cancel(PlanId id) { calls.add("cancel"); }
        private Plan plan(PlanId id, long gen, PlanStatus status, PlanStage s) {
            List<PlanStage> stages = status == PlanStatus.READY ? (twoStages ? List.of(s, stage2) : List.of(s)) : List.of();
            return new Plan(id, gen, gen + 1, status, new Goal(STONE, 5), "input", "policy", "hash-" + gen, null, stages, List.of(), Map.of(), List.of(), List.of(), 0, 0);
        }
    }
    final Plans plans = new Plans();
    boolean dispatchWait, advanceFails, collectUnconfirmed;
    int failAdvanceTimes;
    int batchQuantum = 1;
    Integer machineSlotCapacity;
    boolean rotatingStations, scaledReceipts;
    int stationSequence;
    final List<MachineRun> seen = new ArrayList<>();
    final class Machines implements DriverMachinePort {
        public int batchQuantum(PlanStage spec) { return batchQuantum; }
        public int machineSlotCapacity(PlanStage spec) { return machineSlotCapacity == null ? Math.max(1, spec.batches()) : machineSlotCapacity; }
        public DispatchDecision dispatch(StageRun st, Set<String> busy, Map<String, Integer> stock, long tick) {
            calls.add("dispatch");
            return dispatchWait ? new DispatchDecision(Optional.empty(), true, "RTS-EXEC-005")
                    : rotatingStations ? new DispatchDecision(Optional.of("station-rot-" + (++stationSequence)), false, "")
                    : new DispatchDecision(Optional.of(perStageStations ? "station-" + st.stageIndex() : "station-a"), false, "");
        }
        public MachineRun advance(MachineRun run, long tick) {
            calls.add("advance:" + run.phase()); seen.add(run); if (advanceFails) return null;
            if (failAdvanceTimes > 0) { failAdvanceTimes--; return null; }
            return next(run);
        }
        private MachineRun next(MachineRun run) {
            MachinePhase next = switch (run.phase()) {
                case PREPARE -> MachinePhase.LOAD; case LOAD -> MachinePhase.CONFIGURE; case CONFIGURE -> MachinePhase.START;
                case START -> MachinePhase.WAIT; case WAIT -> MachinePhase.COLLECT; case COLLECT -> MachinePhase.DRAIN;
                case DRAIN -> MachinePhase.RELEASE; case RELEASE -> MachinePhase.DONE; case DONE, FAILED -> run.phase();
            };
            return new MachineRun(run.runId(), run.stationId(), run.recipeRef(), run.batches(), next, run.claims(), run.outputOwner(),
                    run.expectedOutputs(), run.receivedOutputs(), run.receivedExtras(), run.startedTick());
        }
        public MachineRun finishSafely(MachineRun run, long tick) {
            calls.add("finish:" + run.phase());
            return switch (run.phase()) {
                case WAIT, COLLECT, DRAIN, RELEASE -> next(run);
                default -> run;
            };
        }
        public CollectionResult collect(MachineRun run, OutputPolicy policy) {
            calls.add("collect");
            int amount = scaledReceipts ? Math.max(1, run.batches()) : 5;
            Receipt receipt = new Receipt("collect-" + run.runId(), ReceiptKind.COLLECT, STONE.canonical(), amount, amount,
                    collectUnconfirmed ? ReceiptStatus.UNCONFIRMED : ReceiptStatus.CONFIRMED, run.runId(), clock, "{}");
            return new CollectionResult(true, List.of(receipt), "");
        }
    }
    final Machines machines = new Machines();
    static final class FailingStore implements DriverPersistence {
        final DriverPersistence.InMemory delegate = new DriverPersistence.InMemory();
        boolean failSave;
        public Optional<Record> load(String orderId) { return delegate.load(orderId); }
        public void save(Record record) throws Failure { if (failSave) throw new Failure("RTS-EXEC-025"); delegate.save(record); }
    }
    final FailingStore persistence = new FailingStore();
    final List<String> lifecycleCalls = new ArrayList<>();
    boolean rejectLifecycle;
    final DriverWiring.LifecycleBridge lifecycle = new DriverWiring.LifecycleBridge() {
        public boolean opened(ScopeId s, String e, String o) { lifecycleCalls.add("opened:" + o); return !rejectLifecycle; }
        public boolean executing(ScopeId s, String e, String o) { lifecycleCalls.add("executing:" + o); return !rejectLifecycle; }
        public boolean progress(ScopeId s, String e, String o, int p) { lifecycleCalls.add("progress:" + p); return !rejectLifecycle; }
        public boolean completed(ScopeId s, String e, String o, int p) { lifecycleCalls.add("completed:" + p); return !rejectLifecycle; }
        public boolean waitingManual(ScopeId s, String e, String o, String r) { lifecycleCalls.add("waiting:" + r); return !rejectLifecycle; }
        public boolean failed(ScopeId s, String e, String o, String r) { lifecycleCalls.add("failed:" + r); return !rejectLifecycle; }
        public boolean cancelled(ScopeId s, String e, String o, boolean p) { lifecycleCalls.add("cancelled:" + p); return !rejectLifecycle; }
    };
    final DriverWiring wiring;
    final ProductionDriverImpl driver;
    DriverFixture() {
        Observation obs = new Observation(0L, 1L, "driver-test", Confidence.OBSERVED);
        PortTopology topology = new PortTopology("topology-1", 1L, List.of(), Map.of(), List.of(), obs);
        request = new PlanRequest(new PlanId("request-1"), 0L, 1L, new Goal(STONE, 5), Map.of(), obs,
                new RecipeCatalog("catalog-1", 1L, List.of(), List.of()), List.of(), topology, policy, PlanBudget.standard());
        wiring = new DriverWiring(plans, machines, persistence, (orderId, stageId, code, reason) -> evidence.add(code + ":" + reason),
                (id, tick) -> Optional.of(order(id, OrderState.PLANNING)), (order, tick) -> Optional.of(request), lifecycle, () -> clock);
        driver = new ProductionDriverImpl(wiring);
    }
    ProductionOrder order(String id, OrderState state) {
        return new ProductionOrder(id, "task-1", "entry-1", scope, STONE.canonical(), 5, 0, state, 0, "baseline-" + id, 0L);
    }
    ProductionOrder persisted(String id) { return persistence.load(id).orElseThrow().order(); }
    void tick(String id) { driver.tick(id); }
    void driveToComplete(String id) {
        for (int i = 0; i < 20; i++) {
            clock++; tick(id);
            Optional<DriverPersistence.Record> current = persistence.load(id);
            if (current.isPresent() && (current.get().order().state() == OrderState.COMPLETED || current.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
    }
}

final class MachineDriverContractTest {
    @Test void planThenStagesAndMachineRunDriveToConfirmedCompletionThroughCallbacks() {
        DriverFixture f = new DriverFixture(); String id = "order-happy";
        f.driveToComplete(id); DriverPersistence.Record rec = f.persistence.load(id).orElseThrow();
        assertEquals(OrderState.COMPLETED, rec.order().state()); assertEquals(5, rec.order().confirmedProduced()); assertEquals(1, rec.receipts().size());
        assertEquals(ReceiptStatus.CONFIRMED, rec.receipts().get(0).status());
        assertEquals(1, f.calls.stream().filter("preview"::equals).count()); assertEquals(1, f.calls.stream().filter("submit"::equals).count());
        assertEquals(1, f.calls.stream().filter("dispatch"::equals).count()); assertEquals(8, f.calls.stream().filter(s -> s.startsWith("advance:")).count());
        assertEquals(1, f.calls.stream().filter("collect"::equals).count());
        assertTrue(f.lifecycleCalls.contains("opened:" + id)); assertTrue(f.lifecycleCalls.contains("executing:" + id));
        assertTrue(f.lifecycleCalls.contains("progress:5")); assertTrue(f.lifecycleCalls.contains("completed:5"));
        f.tick(id); f.driver.pause(id); assertEquals(OrderState.COMPLETED, f.persisted(id).state(), "terminal tick/pause never revives or replays");
        assertEquals(1, f.calls.stream().filter("collect"::equals).count());
        // Persisted record holds intent/progress/receipt refs only, never Plan/stage/station.
        for (var component : DriverPersistence.Record.class.getRecordComponents())
            assertFalse(component.getType().getName().contains("Plan"), component.getName());
        for (var component : DriverPersistence.Record.class.getRecordComponents())
            assertFalse(component.getType().getName().contains("Stage"), component.getName());
    }
    @Test void preferredStationChangeIsReportedAsDeviationOnSamePlanGeneration() {
        DriverFixture f = new DriverFixture(); f.preferStation(); String id = "order-deviation";
        f.driveToComplete(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state());
        assertTrue(f.seen.stream().allMatch(run -> run.stationId().equals("station-a")));
        assertTrue(f.evidence.stream().anyMatch(s -> s.equals("RTS-EXEC-006:station_changed_within_same_generation")));
        assertEquals(1, f.calls.stream().filter("submit"::equals).count(), "deviation does not edit or recompute the Plan");
    }
    @Test void twoIndependentStagesRunParallelMachinesWithinOneTickAndCompleteTogether() {
        DriverFixture f = new DriverFixture(); f.twoStages = true; f.perStageStations = true; String id = "order-parallel";
        f.driveToComplete(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state()); assertEquals(5, f.persisted(id).confirmedProduced());
        assertEquals(2, f.persistence.load(id).orElseThrow().receipts().size());
        assertEquals(2, f.calls.stream().filter("dispatch"::equals).count());
        assertEquals(2, f.calls.stream().filter("collect"::equals).count());
        assertEquals(1, f.calls.stream().filter("submit"::equals).count());
        assertEquals(2, f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).map(MachineRun::runId).distinct().count());
        long starts = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).map(MachineRun::startedTick).distinct().count();
        assertEquals(1L, starts, "both distinct machines are dispatched in the same tick");
        assertTrue(f.seen.stream().anyMatch(r -> r.stationId().equals("station-0") && r.runId().contains(id + ":0:")));
        assertTrue(f.seen.stream().anyMatch(r -> r.stationId().equals("station-1") && r.runId().contains(id + ":1:")));
    }
    @Test void budgetExhaustedPreviewCallsNoSubmitNoMachineAndNoShortageExecution() {
        DriverFixture f = new DriverFixture(); f.previewStatus = PlanStatus.BUDGET_EXHAUSTED; String id = "order-budget";
        f.tick(id);
        assertEquals(OrderState.WAITING, f.persisted(id).state());
        assertEquals(1, f.calls.stream().filter("preview"::equals).count()); assertEquals(0, f.calls.stream().filter("submit"::equals).count()); assertEquals(0, f.seen.size());
        assertTrue(f.lifecycleCalls.stream().anyMatch(s -> s.startsWith("waiting:RTS-EXEC-016")));
        assertFalse(f.lifecycleCalls.stream().anyMatch(s -> s.startsWith("executing")));
        f.tick(id); assertEquals(2, f.calls.stream().filter("preview"::equals).count()); assertTrue(f.seen.isEmpty(), "non-ready plan never dispatches old/partial stages");
    }
    @Test void dispatchWaitAndMachineAdvanceFailureNeverMarkSuccessOrReplay() {
        DriverFixture f = new DriverFixture(); f.dispatchWait = true; String id = "order-wait";
        for (int i = 0; i < 6; i++) f.tick(id);
        assertEquals(OrderState.WAITING, f.persisted(id).state()); assertEquals(0, f.persisted(id).confirmedProduced());
        assertTrue(f.calls.stream().filter("dispatch"::equals).count() >= 3); assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("advance:") || s.equals("collect")));
        assertTrue(f.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-005")));
        DriverFixture bad = new DriverFixture(); bad.advanceFails = true; String bid = "order-bad";
        for (int i = 0; i < 90 && (!bad.persistence.load(bid).isPresent() || bad.persisted(bid).state() != OrderState.NEEDS_ATTENTION); i++) { bad.clock++; bad.tick(bid); }
        assertEquals(OrderState.NEEDS_ATTENTION, bad.persisted(bid).state()); assertEquals(0, bad.persisted(bid).confirmedProduced());
        assertTrue(bad.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-016")));
        assertTrue(bad.calls.stream().filter("submit"::equals).count() <= 11, "initial plan plus at most ten bounded replans");
        int calls = bad.calls.size(); bad.tick(bid); assertEquals(calls, bad.calls.size(), "attention state retries nothing");
        assertFalse(bad.lifecycleCalls.stream().anyMatch(s -> s.startsWith("completed")));
    }
    @Test void unconfirmedCollectionIsEvidenceOnlyNeverCountsOrReleaseOrReplays() {
        DriverFixture f = new DriverFixture(); f.collectUnconfirmed = true; String id = "order-unconfirmed";
        f.driveToComplete(id);
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state()); assertEquals(0, f.persisted(id).confirmedProduced());
        assertTrue(f.evidence.stream().anyMatch(s -> s.startsWith("RTS-RES-012")));
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        assertEquals(0, f.lifecycleCalls.stream().filter(s -> s.startsWith("progress")).count());
        assertEquals(1, f.calls.stream().filter("collect"::equals).count()); int calls = f.calls.size(); f.tick(id); assertEquals(calls, f.calls.size());
    }
    @Test void sameStageSlicesDispatchAdvanceCollectInParallelAndAggregateConfirmedOnce() {
        DriverFixture f = new DriverFixture(); String id = "order-same-stage-slices";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 7, Map.of(DriverFixture.STONE, 14),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 2; f.machineSlotCapacity = 4; f.rotatingStations = true; f.scaledReceipts = true;
        for (int i = 0; i < 80; i++) {
            f.clock++; f.tick(id);
            Optional<DriverPersistence.Record> current = f.persistence.load(id);
            if (current.isPresent() && (current.get().order().state() == OrderState.COMPLETED
                    || current.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        DriverPersistence.Record rec = f.persistence.load(id).orElseThrow();
        assertEquals(OrderState.COMPLETED, rec.order().state(), f.evidence.toString());
        assertEquals(5, rec.order().confirmedProduced());
        assertEquals(1, f.calls.stream().filter("submit"::equals).count());
        assertEquals(4, f.calls.stream().filter("dispatch"::equals).count(), "7 batches / 2 per machine = four slices");
        assertEquals(4, f.calls.stream().filter("collect"::equals).count());
        assertEquals(32, f.calls.stream().filter(s -> s.startsWith("advance:")).count(), "four slices x eight phases");
        List<MachineRun> firstPhase = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(4, firstPhase.stream().map(MachineRun::runId).distinct().count());
        assertEquals(4, firstPhase.stream().map(MachineRun::stationId).distinct().count());
        assertEquals(1L, firstPhase.stream().map(MachineRun::startedTick).distinct().count(),
                "all ready slices of the stage dispatch in the same tick on distinct stations");
        assertEquals(Set.of(1, 2), firstPhase.stream().map(MachineRun::batches).collect(java.util.stream.Collectors.toSet()));
        assertEquals(4, rec.receipts().size());
        assertEquals(7, rec.receipts().stream().mapToInt(DriverPersistence.ReceiptRef::observed).sum(),
                "per-slice receipts are recorded once each");
        assertEquals(List.of("progress:2", "progress:4", "progress:5"),
                f.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).toList(),
                "confirmed totals aggregate monotonically once and clamp at target");
        assertEquals(1, f.lifecycleCalls.stream().filter("completed:5"::equals).count());
        assertEquals(4, firstPhase.stream().map(MachineRun::outputOwner).map(OutputOwner::claimId).distinct().count());
        int calls = f.calls.size(); f.tick(id); assertEquals(calls, f.calls.size(), "terminal slices never replay");
    }
    @Test void sameStationSerializesStageSlicesAndGlobalMachineBoundIsThirtyTwo() {
        DriverFixture serial = new DriverFixture(); String sid = "order-serial-station";
        serial.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 4, Map.of(DriverFixture.STONE, 8),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        serial.batchQuantum = 2; serial.machineSlotCapacity = 2; serial.rotatingStations = false;
        for (int i = 0; i < 100; i++) {
            serial.clock++; serial.tick(sid);
            Optional<DriverPersistence.Record> current = serial.persistence.load(sid);
            if (current.isPresent() && (current.get().order().state() == OrderState.COMPLETED
                    || current.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.COMPLETED, serial.persisted(sid).state(), serial.evidence.toString());
        assertEquals(4, serial.calls.stream().filter("collect"::equals).count());
        List<MachineRun> serialPrepare = serial.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(4, serialPrepare.size(), "four slices eventually acquire the shared station");
        assertEquals(1, serialPrepare.stream().map(MachineRun::stationId).distinct().count(),
                "all slices share the single physical station");
        assertEquals(4L, serialPrepare.stream().map(MachineRun::startedTick).distinct().count(),
                "same station is never dispatched twice in parallel");
        assertEquals(1, serial.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).count(),
                "each confirmed receipt aggregates once; capped total does not duplicate progress");
        assertEquals(5, serial.persisted(sid).confirmedProduced());

        DriverFixture capped = new DriverFixture(); String cid = "order-concurrency-cap";
        capped.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 40, Map.of(DriverFixture.STONE, 80),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        capped.batchQuantum = 1; capped.machineSlotCapacity = 1; capped.rotatingStations = true; capped.scaledReceipts = true;
        capped.clock++; capped.tick(cid);
        capped.clock++; capped.tick(cid);
        capped.clock++; capped.tick(cid);
        assertEquals(32, capped.calls.stream().filter("dispatch"::equals).count(),
                "maxConcurrentMachines caps same-stage slice dispatch at 32");
        assertEquals(32, capped.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).map(MachineRun::runId).distinct().count());
        assertEquals(32, capped.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE)
                .map(MachineRun::stationId).distinct().count());
        assertEquals(32, capped.calls.stream().filter("dispatch"::equals).count(),
                "no further slice dispatches while thirty-two are active");
    }
}
