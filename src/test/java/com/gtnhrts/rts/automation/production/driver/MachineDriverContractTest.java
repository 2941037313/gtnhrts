package com.gtnhrts.rts.automation.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.dispatch.*;
import com.gtnhrts.rts.automation.production.actions.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.*;
import java.lang.reflect.Proxy;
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
    final Map<PlanStage, SharedGroup> sharedGroups = new HashMap<>();
    Map<String, Integer> consumedObserved = Map.of();
    Set<String> emptyPortsConfirmed = Set.of();
    final Map<PlanStage, DriverMachinePort.SharedInputEvidence> sharedInputEvidence = new HashMap<>();
    boolean p067Strict, gateEvidenceMissing;
    boolean gateMachineStopped = true, gateTailingsResolved = true, gateCatalystReturned = true,
            gateOutputReadbackConfirmed = true, gateOutputPortsEmpty = true, gateOutputBlocked = false,
            gateSharedGroupReady = true;
    int gateLocalTopUpsUsed, gateOrderReplansUsed;
    Set<String> gateExplicitLeaveConfirmed = Set.of();
    MachineActionExecutor p066Executor;
    Recipe p066Recipe;
    Map<String, String> p066Configuration = Map.of();
    boolean useSiteDispatcher;
    boolean siteNoStations;
    final Map<PlanStage, Ae2Request> ae2Drafts = new HashMap<>();
    final Map<PlanStage, LpOrder> lpDrafts = new HashMap<>();
    DriverMachinePort.ReplanNeed replanNeed;
    String replanNeedId;
    final List<String> p066ControlCalls = new ArrayList<>();
    final List<MachineRun> seen = new ArrayList<>();
    final class Machines implements DriverMachinePort {
        public Optional<SharedGroup> sharedGroup(PlanStage spec) { return Optional.ofNullable(sharedGroups.get(spec)); }
        public Map<String, Integer> observedConsumed(PlanStage spec, MachineRun slice, CollectionResult result) { return consumedObserved; }
        public Set<String> confirmedEmptyPorts(MachineRun slice, CollectionResult result) { return emptyPortsConfirmed; }
        public MachineActionExecutor actionExecutor() { return p066Executor; }
        public Optional<MachineActionRequest> actionRequest(PlanStage spec, StageRun slice, MachineRun run,
                MachineActionKind kind, String actionId, long tick) {
            if (p066Executor == null) return Optional.empty();
            Recipe recipe = p066Recipe != null ? p066Recipe : new Recipe(new RecipeId(run.recipeRef()), "test", RecipeKind.MACHINE, "test:group",
                    List.of(), List.of(), new RecipeConditions(1, 300, false, 0, List.of(), Set.of(), true, true),
                    null, 100, Set.of());
            MachineActionRequest.ActionSpec actionSpec = p066Recipe == null ? MachineActionRequest.ActionSpec.standard()
                    : new MachineActionRequest.ActionSpec(Map.of(), p066Configuration,
                            new StorageRef(new StorageId("chest-1"), "test.storage"), 2400L, 60, 200);
            return Optional.of(new MachineActionRequest(run.outputOwner().orderId(), run.outputOwner().stageIndex(),
                    slice.planGeneration(), run.runId(), actionId, run, slice, run.stationId(), slice.planStageId(),
                    recipe, run.batches(), run.claims(), tick, tick + 1000L, Map.of(), CancelToken.none(),
                    actionSpec));
        }
        public List<PortClaim> actionClaims(PlanStage spec, String orderId, int stageIndex, String runId, long tick) {
            if (p066Recipe == null) return List.of();
            return List.of(
                    new PortClaim(runId + ":load", orderId, stageIndex, "g-load", Set.of("in-port"), ClaimKind.LOAD, ClaimState.HELD, tick),
                    new PortClaim(runId + ":run", orderId, stageIndex, "g-run", Set.of("power-port"), ClaimKind.RUN, ClaimState.HELD, tick),
                    new PortClaim(runId, orderId, stageIndex, "g-collect", Set.of("out-port"), ClaimKind.COLLECT, ClaimState.HELD, tick));
        }
        public Optional<DispatchRequest> siteDispatchRequest(PlanStage spec, StageRun slice, Set<String> busy,
                Map<String, Integer> stock, List<PortClaim> heldClaims, long tick) {
            if (!useSiteDispatcher) return Optional.empty();
            Observation obs = new Observation(0L, 1L, "driver-test", Confidence.OBSERVED);
            PortTopology topology = new PortTopology("topology-1", 1L, List.of(), Map.of(), List.of(), obs);
            List<Station> stations = new ArrayList<>();
            for (String stationId : siteNoStations ? List.<String>of() : List.of("s-first", "s-second")) {
                if (busy.contains(stationId)) continue;
                MachineSpec machineSpec = new MachineSpec("machine:" + stationId, "group", EnumSet.allOf(RecipeKind.class),
                        10, 5000, true, true, 4, 4, 4, 4, 10000, 10000);
                MachineCapability capability = new MachineCapability(1, 0, false, Set.of(1), 4, 4, 4, 4, 10000,
                        true, Set.of("group"), Evidence.CONFIRMED);
                stations.add(new Station(new StationId(stationId), new WorldPos(0, new BlockPos(stationId.equals("s-first") ? 1 : 2, 64, 0)),
                        machineSpec, capability, TriState.YES, TriState.YES, false, Set.of(), obs));
            }
            DispatchPolicy policy = new DispatchPolicy(true, true, true, 2, true, DispatchBudget.standard(), false, Integer.MAX_VALUE);
            return Optional.of(new DispatchRequest(spec, stations, topology, heldClaims, policy, CancelToken.none(),
                    StageRequirements.none(), null, tick, null));
        }
        public Optional<Ae2Request> ae2Draft(PlanStage stage, ProductionOrder order, long tick) {
            return Optional.ofNullable(ae2Drafts.get(stage));
        }
        public Optional<LpOrder> lpDraft(PlanStage stage, ProductionOrder order, long tick) {
            return Optional.ofNullable(lpDrafts.get(stage));
        }
        public DriverMachinePort.ReplanNeed replanNeed(PlanStage stage, ProductionOrder order, long tick) {
            return DriverFixture.this.replanNeed == null ? DriverMachinePort.ReplanNeed.NONE : DriverFixture.this.replanNeed;
        }
        public String replanNeedId(PlanStage stage, ProductionOrder order, DriverMachinePort.ReplanNeed need) {
            return replanNeedId == null ? "" : replanNeedId;
        }
        public Optional<DriverMachinePort.SharedInputEvidence> sharedInputEvidence(PlanStage spec, String orderId, int stageIndex) {
            return Optional.ofNullable(sharedInputEvidence.get(spec));
        }
        public Optional<ReleaseGate.Input> releaseInput(PlanStage spec, MachineRun slice, CollectionResult result, OutputPolicy policy) {
            calls.add("release-input");
            if (gateEvidenceMissing) return Optional.empty();
            List<OutputSpec> outputs = List.of(new OutputSpec(STONE, null, 5, 10000, OutputRole.PRIMARY));
            Map<String, Integer> received = new LinkedHashMap<>();
            for (Receipt receipt : result.receipts())
                if (receipt.key().equals(STONE.canonical())
                        && (receipt.status() == ReceiptStatus.CONFIRMED || receipt.status() == ReceiptStatus.PARTIAL))
                    received.merge(STONE.canonical(), receipt.observed(), Integer::sum);
            Map<String, Integer> expected = p067Strict ? slice.expectedOutputs() : received;
            CollectionPlan plan;
            try {
                plan = new CollectionPlan(slice.runId(), slice.recipeRef(), slice.batches(), outputs, expected, received, Map.of());
            } catch (RuntimeException invalidEvidence) {
                return Optional.empty();
            }
            return Optional.of(new ReleaseGate.Input(plan, policy, gateMachineStopped, gateTailingsResolved,
                    gateCatalystReturned, gateOutputReadbackConfirmed, gateOutputPortsEmpty, gateOutputBlocked,
                    gateSharedGroupReady, gateExplicitLeaveConfirmed, gateLocalTopUpsUsed, gateOrderReplansUsed));
        }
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
    final FailingStore persistence;
    final DriverPersistence injectedStore;
    final DriverWiring.LifecycleBridge lifecycleBridge;
    String entryId = "entry-1";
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
    DriverFixture() { this(null, null); }
    DriverFixture(DriverPersistence externalPersistence) { this(externalPersistence, null); }
    DriverFixture(DriverPersistence externalPersistence, DriverWiring.LifecycleBridge bridge) {
        persistence = new FailingStore();
        injectedStore = externalPersistence == null ? persistence : externalPersistence;
        lifecycleBridge = bridge == null ? lifecycle : bridge;
        Observation obs = new Observation(0L, 1L, "driver-test", Confidence.OBSERVED);
        PortTopology topology = new PortTopology("topology-1", 1L, List.of(), Map.of(), List.of(), obs);
        request = new PlanRequest(new PlanId("request-1"), 0L, 1L, new Goal(STONE, 5), Map.of(), obs,
                new RecipeCatalog("catalog-1", 1L, List.of(), List.of()), List.of(), topology, policy, PlanBudget.standard());
        wiring = new DriverWiring(plans, machines, injectedStore, (orderId, stageId, code, reason) -> evidence.add(code + ":" + reason),
                (id, tick) -> Optional.of(order(id, OrderState.PLANNING)), (order, tick) -> Optional.of(request), lifecycleBridge, () -> clock);
        driver = new ProductionDriverImpl(wiring);
    }
    ProductionOrder order(String id, OrderState state) {
        return new ProductionOrder(id, "task-1", entryId, scope, STONE.canonical(), 5, 0, state, 0, "baseline-" + id, 0L);
    }
    ProductionOrder persisted(String id) { return injectedStore.load(id).orElseThrow().order(); }
    void tick(String id) { driver.tick(id); }
    void driveToComplete(String id) {
        for (int i = 0; i < 20; i++) {
            clock++; tick(id);
            Optional<DriverPersistence.Record> current = persistence.load(id);
            if (current.isPresent() && (current.get().order().state() == OrderState.COMPLETED || current.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
    }
}

final class P066Harness {
    final String station = "station-a";
    final List<String> performed = new ArrayList<>();
    final Map<String, Integer> inputs = new LinkedHashMap<>();
    final Map<String, Integer> outputs = new LinkedHashMap<>();
    final Map<String, String> configuration = new LinkedHashMap<>();
    final Map<String, String> desired = Map.of("circuit", "0", "mode", "auto", "facing", "north", "recipe", "minecraft:stone");
    final Recipe recipe;
    final ItemKey stone = ItemKey.of("minecraft:stone", 0, "");
    MachinePhase phase = MachinePhase.LOAD;
    boolean running, uncertainLoad, loadStale, blockAfterStart;
    int sourceUnits = 100;
    String lastActionId = "", recipeRef = "minecraft:stone";
    boolean outputBlocked, outputCapacityAvailable = true;
    long revision = 1L;
    OutputOwner owner;
    P066Harness() {
        recipe = new Recipe(new RecipeId("minecraft:stone"), "test", RecipeKind.MACHINE, "test:group",
                List.of(new Ingredient(List.of(stone), List.of(), 2, IngredientUse.CONSUME, 10000, 1, 0)),
                List.of(new OutputSpec(stone, null, 5, 10000, OutputRole.PRIMARY)),
                new RecipeConditions(1, 0, false, 0, List.of(), Set.of("test:machine"), true, false),
                null, 100, Set.of());
    }
    Optional<MachineActionPorts.MachineObservation> observe(String id) {
        if (!id.equals(station)) return Optional.empty();
        return Optional.of(new MachineActionPorts.MachineObservation(id, true, true, true, true, "test:machine", 1, 0, false,
                phase, running, recipeRef, running, running ? 100 : 0, inputs, outputs, Set.of(0), outputCapacityAvailable, outputBlocked, "",
                configuration, owner, Set.of(), lastActionId, revision));
    }
    MachineActionPorts.Actuation perform(MachineActionKind kind, MachineActionRequest request, String key, int amount,
            Map<String, String> config) {
        performed.add(kind.name());
        lastActionId = request.actionId();
        owner = request.run().outputOwner();
        switch (kind) {
            case LOAD -> {
                if (uncertainLoad) return MachineActionPorts.Actuation.uncertain(ActionEvidence.of("lost_ack", "true"));
                inputs.merge(key, amount, Integer::sum);
                return MachineActionPorts.Actuation.applied(Map.of(key, amount), ActionEvidence.of("deposit", "readback"));
            }
            case CONFIGURE -> {
                configuration.putAll(config);
                return MachineActionPorts.Actuation.applied(Map.of(), ActionEvidence.of("configured", "readback"));
            }
            case START -> {
                running = true; phase = MachinePhase.DONE; recipeRef = request.run().recipeRef();
                outputs.put(stone.canonical(), 5);
                if (blockAfterStart) { outputBlocked = true; outputCapacityAvailable = false; }
                return MachineActionPorts.Actuation.applied(Map.of(), ActionEvidence.of("started", "readback"));
            }
            case COLLECT -> {
                int left = Math.max(0, outputs.getOrDefault(key, 0) - amount);
                if (left == 0) outputs.remove(key); else outputs.put(key, left);
                return MachineActionPorts.Actuation.applied(Map.of(key, amount), ActionEvidence.of("collected", "readback"));
            }
            case WAIT -> { return MachineActionPorts.Actuation.applied(Map.of(), ActionEvidence.empty()); }
        }
        return MachineActionPorts.Actuation.rejected(MachineActionExecutor.TRANSITION_ILLEGAL, ActionEvidence.empty());
    }
    MachineActionExecutor executor() {
        StorageId storageId = new StorageId("chest-1");
        StorageSnapshot source = new StorageSnapshot(storageId, 1L, 1L, Source.CONTAINER,
                loadStale ? com.gtnhrts.rts.api.storage.Confidence.UNKNOWN : com.gtnhrts.rts.api.storage.Confidence.CONFIRMED,
                List.of(new StorageEntry(new SlotRef(storageId, 0), stone, sourceUnits,
                        Unit.COUNT, 4096, com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, 1L)), List.of());
        Object nil = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{InteractionPort.class},
                (p, m, a) -> null);
        StorageService storage = (StorageService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{StorageService.class, StorageProvider.class}, (p, m, a) -> switch (m.getName()) {
                    case "snapshot", "read" -> source;
                    case "providerId" -> "test.storage";
                    case "supports" -> true;
                    case "knownStorages" -> List.of();
                    default -> null;
                });
        WorldQuery world = (WorldQuery) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{WorldQuery.class}, (p, m, a) -> m.getName().equals("revision") ? 1L : null);
        ControlLease lease = new ControlLease(1L, TaskId.parse("00000000-0000-0000-0000-000000000073"), 1L, 1L);
        PlayerControl control = (PlayerControl) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PlayerControl.class}, (p, m, a) -> switch (m.getName()) {
                    case "owner" -> ControlOwner.AUTO;
                    case "state" -> new PlayerControlState(ControlOwner.AUTO, PlayerControl.Reason.NONE, 0L, 1L, lease);
                    case "canAutoRun" -> true;
                    case "sinceTick" -> 0L;
                    default -> null;
                });
        MachineActionPorts ports = new MachineActionPorts((InteractionPort) nil, storage, (StorageProvider) storage,
                world, control, this::observe, this::perform);
        return new MachineActionExecutor(ports);
    }
}

final class RecordingAe2Port implements Ae2Port {
    int submits, polls; boolean hidden;
    Ae2Request current, draft;
    public Ae2Request submit(Ae2Request value) {
        submits++; if (submits == 1) { draft = value; current = copy(value, Ae2RequestState.SUBMITTED, 0); }
        return current;
    }
    public Ae2Request poll(String requestId) { polls++; return hidden ? null : current; }
    void set(Ae2RequestState state, int confirmed) { current = copy(current, state, confirmed); }
    private static Ae2Request copy(Ae2Request value, Ae2RequestState state, int confirmed) {
        return new Ae2Request(value.requestId(), value.orderId(), value.stageId(), value.continuationOf(), value.kind(),
                value.gridIdentity(), value.terminalRef(), value.key(), value.requested(), confirmed, state,
                value.submittedTick(), value.evidence());
    }
}
final class RecordingLpPort implements LpPort {
    int submits, polls; boolean hidden;
    boolean rejectOutstanding;
    LpOrder current, draft;
    public LpOrder submit(LpOrder value) {
        if (rejectOutstanding) return value;
        submits++; if (submits == 1) { draft = value; current = copy(value, LpOrderState.SUBMITTED, value.remaining(), 1L); }
        return current;
    }
    public LpOrder poll(String orderId) { polls++; return hidden || current == null ? null : current; }
    void set(LpOrderState state, int remaining) { current = copy(current, state, remaining, current.lastConfirmedTick() + 1); }
    private static LpOrder copy(LpOrder value, LpOrderState state, int remaining, long confirmedTick) {
        return new LpOrder(value.orderId(), value.worldKey(), value.playerKey(), value.itemKey(), remaining,
                value.tablePos(), state, value.createdAtTick(), confirmedTick, value.orderFileRef());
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
    @Test void stageConstraintsExposeGuaranteedOnlyAndEnforceConsumedUpperBound() {
        ItemKey bonus = ItemKey.of("minecraft:gold_ingot", 0, "");
        DriverFixture f = new DriverFixture(); String id = "order-stage-constraints";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 4, Map.of(DriverFixture.STONE, 4),
                Map.of(DriverFixture.STONE, 5), Map.of(bonus, 3), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 2; f.machineSlotCapacity = 2; f.rotatingStations = true;
        f.consumedObserved = Map.of(DriverFixture.STONE.canonical(), 1);
        for (int i = 0; i < 80; i++) {
            f.clock++; f.tick(id);
            Optional<DriverPersistence.Record> r = f.persistence.load(id);
            if (r.isPresent() && (r.get().order().state() == OrderState.COMPLETED
                    || r.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(4, prepares.size());
        int totalExpected = 0;
        for (MachineRun run : prepares) {
            int expected = run.expectedOutputs().getOrDefault(DriverFixture.STONE.canonical(), 0);
            assertTrue(expected > 0);
            assertFalse(run.expectedOutputs().containsKey(bonus.canonical()), "chanced output is never promised as guaranteed");
            totalExpected += expected;
        }
        assertEquals(5, totalExpected, "guaranteed outputs are distributed across slices without double counting");
        assertEquals(List.of("progress:5"), f.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).toList());

        DriverFixture over = new DriverFixture(); String oid = "order-consumed-over";
        over.stage = f.stage; over.batchQuantum = 2; over.machineSlotCapacity = 2; over.rotatingStations = true;
        over.consumedObserved = Map.of(DriverFixture.STONE.canonical(), 2);
        for (int i = 0; i < 60; i++) {
            over.clock++; over.tick(oid);
            Optional<DriverPersistence.Record> r = over.persistence.load(oid);
            if (r.isPresent() && (r.get().order().state() == OrderState.COMPLETED
                    || r.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.NEEDS_ATTENTION, over.persisted(oid).state());
        assertTrue(over.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-016:consumed_upper_exceeded")), over.evidence.toString());
        assertTrue(over.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
    }
    @Test void sharedOutputClaimNeedsAllMembersAndEmptyPortsAndCountsConfirmedOnce() {
        DriverFixture f = new DriverFixture(); String id = "order-shared-output";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 2, Map.of(DriverFixture.STONE, 4),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 1; f.machineSlotCapacity = 1; f.rotatingStations = true; f.scaledReceipts = false;
        SharedGroup group = new SharedGroup("group-out", SharedKind.OUTPUT_ITEM,
                Set.of("station-rot-1", "station-rot-2", "station-rot-3"), Set.of("out-port"), 1, null, "minecraft:stone");
        f.sharedGroups.put(f.stage, group);
        PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 1L);
        f.wiring.withPortClaims(scheduler);
        f.emptyPortsConfirmed = Set.of("out-port");
        for (int i = 0; i < 14; i++) { f.clock++; f.tick(id); }
        DriverPersistence.Record waiting = f.persistence.load(id).orElseThrow();
        assertEquals(OrderState.RUNNING, waiting.order().state(), f.evidence.toString());
        assertEquals(5, waiting.order().confirmedProduced());
        List<PortClaim> held = scheduler.heldBy("group-out");
        assertEquals(1, held.size());
        String claimId = held.get(0).claimId();
        List<String> missingMembers = scheduler.outputs().uncollectedMembers(claimId);
        assertEquals(List.of("station-rot-3"), missingMembers);
        assertEquals(1, scheduler.outputs().emptyCheckCount(claimId), "duplicate port-empty confirmation is not counted twice");
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size());
        assertEquals(1, prepares.stream().map(r -> r.outputOwner().claimId()).distinct().count(),
                "shared output owner comes from P068 coordinator, not a second local owner");
        assertFalse(scheduler.outputs().canRelease(claimId), "missing member prevents release");
        assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("completed")), "stage cannot be DONE before shared output release");
        scheduler.outputs().recordMemberCollected(claimId, "station-rot-3");
        f.clock++; f.tick(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        assertTrue(scheduler.heldBy("group-out").isEmpty());
        assertEquals(List.of("progress:5"), f.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).toList());
        assertEquals(1, f.lifecycleCalls.stream().filter("completed:5"::equals).count());
    }
    @Test void sharedInputGroupSingleFeedSerializesSlicesAndReusesOneStageClaim() {
        DriverFixture f = new DriverFixture(); String id = "order-shared-input";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 4, Map.of(DriverFixture.STONE, 8),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 2; f.machineSlotCapacity = 4; f.rotatingStations = true; f.scaledReceipts = false;
        SharedGroup group = new SharedGroup("group-in", SharedKind.INPUT_ITEM,
                Set.of("station-rot-1", "station-rot-2", "station-rot-3", "station-rot-4"), Set.of("in-port"), 1, null, "minecraft:stone");
        f.sharedGroups.put(f.stage, group);
        PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 1L);
        f.wiring.withPortClaims(scheduler);
        List<SharedInputMerger.Contribution> contributions = List.of(new SharedInputMerger.Contribution(id, 0, 8));
        f.sharedInputEvidence.put(f.stage, new DriverMachinePort.SharedInputEvidence("minecraft:stone", contributions, 10));
        for (int i = 0; i < 80; i++) {
            f.clock++; f.tick(id);
            Optional<DriverPersistence.Record> r = f.persistence.load(id);
            if (r.isPresent() && (r.get().order().state() == OrderState.COMPLETED
                    || r.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size());
        assertEquals(Set.of(2), prepares.stream().map(MachineRun::batches).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2L, prepares.stream().map(MachineRun::startedTick).distinct().count(),
                "single feed allows only one active slice of the group at a time");
        assertEquals(List.of("progress:5"), f.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).toList());
        assertTrue(scheduler.heldBy("group-in").isEmpty());
        assertEquals(0, scheduler.occupiedPorts().size());
        assertEquals(1, scheduler.inputMerger().feeds().size());
        assertEquals(8, scheduler.inputMerger().attributedTo(id, 0));
        assertEquals(1, scheduler.inputMerger().feeds().get(0).physicalDeposits());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("shared_input_merged")
                && s.contains("availableBefore=10") && s.contains("total=8") && s.contains("physicalDeposits=1")), f.evidence.toString());
        SharedInputMerger.Result retry = scheduler.inputMerger().merge(group, "minecraft:stone", contributions, 10, f.clock + 1);
        assertFalse(retry.newlyCommitted());
        assertEquals(0, retry.newlyDeducted(), "same logical merge is idempotent and never double-deducts");
        assertEquals(1, scheduler.inputMerger().feeds().size());
    }
    @Test void sharedPortClaimBlocksSecondStageUntilReleaseThenSecondProceeds() {
        DriverFixture f = new DriverFixture(); String id = "order-shared-port-fairness";
        f.twoStages = true; f.perStageStations = true;
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 1, Map.of(DriverFixture.STONE, 2),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.stage2 = new PlanStage(1, "stage-1", new RecipeId("minecraft:stone"), 1, Map.of(DriverFixture.STONE, 2),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        SharedGroup group = new SharedGroup("shared-port", SharedKind.INPUT_ITEM,
                Set.of("station-0", "station-1"), Set.of("port-a"), 1, null, "minecraft:stone");
        f.sharedGroups.put(f.stage, group); f.sharedGroups.put(f.stage2, group);
        f.sharedInputEvidence.put(f.stage, new DriverMachinePort.SharedInputEvidence("minecraft:stone",
                List.of(new SharedInputMerger.Contribution(id, 0, 2)), 10));
        f.sharedInputEvidence.put(f.stage2, new DriverMachinePort.SharedInputEvidence("minecraft:stone",
                List.of(new SharedInputMerger.Contribution(id, 1, 2)), 10));
        PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 1L);
        f.wiring.withPortClaims(scheduler);
        for (int i = 0; i < 80; i++) {
            f.clock++; f.tick(id);
            Optional<DriverPersistence.Record> r = f.persistence.load(id);
            if (r.isPresent() && (r.get().order().state() == OrderState.COMPLETED
                    || r.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size());
        assertEquals("station-0", prepares.get(0).stationId());
        assertEquals("station-1", prepares.get(1).stationId());
        assertTrue(prepares.get(0).startedTick() < prepares.get(1).startedTick(),
                "physical shared port held by stage0 blocks stage1 claim until release");
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("shared_claim_wait")), f.evidence.toString());
        assertTrue(scheduler.heldBy("shared-port").isEmpty());
        assertTrue(scheduler.occupiedPorts().isEmpty());
    }
    private static void driveP067(DriverFixture f, String id) {
        for (int i = 0; i < 80; i++) {
            f.clock++; f.tick(id);
            Optional<DriverPersistence.Record> r = f.persistence.load(id);
            if (r.isPresent() && (r.get().order().state() == OrderState.COMPLETED
                    || r.get().order().state() == OrderState.NEEDS_ATTENTION)) break;
        }
    }
    @Test void p067ReleaseGateBlocksShortfallAndSettledFlagsAndOnlyPassesOnce() {
        DriverFixture ok = new DriverFixture(); ok.p067Strict = true; String okId = "order-p067-ok";
        driveP067(ok, okId);
        assertEquals(OrderState.COMPLETED, ok.persisted(okId).state(), ok.evidence.toString());
        assertEquals(1, ok.calls.stream().filter("release-input"::equals).count());
        assertEquals(1, ok.lifecycleCalls.stream().filter("completed:5"::equals).count());
        int calls = ok.calls.size(); ok.tick(okId); assertEquals(calls, ok.calls.size());

        DriverFixture shortfall = new DriverFixture(); shortfall.p067Strict = true; shortfall.scaledReceipts = true;
        driveP067(shortfall, "order-p067-shortfall");
        assertEquals(OrderState.NEEDS_ATTENTION, shortfall.persisted("order-p067-shortfall").state());
        assertTrue(shortfall.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-011:p067_release_blocked")), shortfall.evidence.toString());
        assertTrue(shortfall.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));

        DriverFixture unconfirmed = new DriverFixture(); unconfirmed.p067Strict = true; unconfirmed.collectUnconfirmed = true;
        driveP067(unconfirmed, "order-p067-unconfirmed");
        assertEquals(OrderState.NEEDS_ATTENTION, unconfirmed.persisted("order-p067-unconfirmed").state());
        assertTrue(unconfirmed.evidence.stream().anyMatch(s -> s.startsWith("RTS-RES-012")), unconfirmed.evidence.toString());
        assertTrue(unconfirmed.calls.stream().noneMatch("release-input"::equals));
        assertTrue(unconfirmed.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));

        for (String caseName : List.of("readback", "tailings", "ports", "shared", "missing")) {
            DriverFixture bad = new DriverFixture(); bad.p067Strict = true; String badId = "order-p067-" + caseName;
            switch (caseName) {
                case "readback" -> bad.gateOutputReadbackConfirmed = false;
                case "tailings" -> bad.gateTailingsResolved = false;
                case "ports" -> bad.gateOutputPortsEmpty = false;
                case "shared" -> bad.gateSharedGroupReady = false;
                default -> bad.gateEvidenceMissing = true;
            }
            driveP067(bad, badId);
            assertEquals(OrderState.NEEDS_ATTENTION, bad.persisted(badId).state(), caseName + " " + bad.evidence);
            assertTrue(bad.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")), caseName);
            assertTrue(bad.persistence.load(badId).orElseThrow().receipts().isEmpty(), caseName + " blocked collect commits no receipt");
            String expectedCode = switch (caseName) {
                case "readback", "missing" -> "RTS-EXEC-008";
                case "tailings", "ports" -> "RTS-EXEC-013";
                default -> "RTS-EXEC-012";
            };
            assertTrue(bad.evidence.stream().anyMatch(s -> s.contains(expectedCode) && s.contains("p067_release_blocked")
                    || caseName.equals("missing") && s.contains("p067_release_evidence_missing")), caseName + " " + bad.evidence);
        }
    }
    @Test void sharedInputMissingEvidenceOrInsufficientAvailableFailsClosedBeforeDispatch() {
        for (String caseName : List.of("missing", "insufficient")) {
            DriverFixture f = new DriverFixture(); String id = "order-input-" + caseName;
            f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 4, Map.of(DriverFixture.STONE, 8),
                    Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
            f.batchQuantum = 2; f.machineSlotCapacity = 4; f.rotatingStations = true;
            SharedGroup group = new SharedGroup("group-in", SharedKind.INPUT_ITEM,
                    Set.of("station-rot-1", "station-rot-2", "station-rot-3", "station-rot-4"), Set.of("in-port"), 1, null, "minecraft:stone");
            f.sharedGroups.put(f.stage, group);
            PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 1L);
            f.wiring.withPortClaims(scheduler);
            if (caseName.equals("insufficient")) {
                f.sharedInputEvidence.put(f.stage, new DriverMachinePort.SharedInputEvidence("minecraft:stone",
                        List.of(new SharedInputMerger.Contribution(id, 0, 8)), 5));
            }
            for (int i = 0; i < 20; i++) { f.clock++; f.tick(id); }
            assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
            assertTrue(f.calls.stream().noneMatch("dispatch"::equals));
            assertTrue(f.seen.isEmpty());
            assertTrue(scheduler.inputMerger().feeds().isEmpty());
            assertTrue(f.evidence.stream().anyMatch(s -> caseName.equals("missing")
                    ? s.contains("RTS-EXEC-006:shared_input_evidence_missing")
                    : s.contains("RTS-EXEC-006:shared_input_merge_rejected")), f.evidence.toString());
            assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        }
    }
    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
    @Test void p066ActionExecutorIsActuallyCalledAndFailureStopsWithoutNeutralAdvance() {
        java.util.function.Function<java.lang.reflect.Method, Object> defaultValue = m -> {
            Class<?> rt = m.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class) return 0;
            if (rt == long.class) return 0L;
            return null;
        };
        InteractionPort interaction = proxy(InteractionPort.class, (p, m, a) -> defaultValue);
        StorageService storage = proxy(StorageService.class, (p, m, a) -> defaultValue);
        StorageProvider provider = proxy(StorageProvider.class, (p, m, a) -> defaultValue);
        WorldQuery world = proxy(WorldQuery.class, (p, m, a) -> defaultValue);
        PlayerControl control = proxy(PlayerControl.class, (p, m, a) -> {
            if (m.getName().equals("state")) {
                return new PlayerControlState(ControlOwner.PLAYER, PlayerControl.Reason.NONE, 0L, 1L, null);
            }
            return defaultValue;
        });
        MachineActionPorts.MachineTelemetry telemetry = id -> Optional.empty();
        MachineActionPorts.MachineActuator actuator = (kind, request, key, amount, config) ->
                MachineActionPorts.Actuation.rejected(MachineActionExecutor.TRANSITION_ILLEGAL, ActionEvidence.empty());
        DriverFixture f = new DriverFixture();
        f.p066Executor = new MachineActionExecutor(new MachineActionPorts(interaction, storage, provider, world,
                control, telemetry, actuator));
        String id = "order-p066-fail-closed";
        driveP067(f, id);
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("RTS-EXEC-028") && s.contains("p066_action_FAILED")), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("p066_action:LOAD:FAILED:receipts=0")), f.evidence.toString());
        assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("advance:")), "P066 path must not use neutral advance stub");
        assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("completed")));
    }
    @Test void p078SiteDispatcherIsActuallyCalledAndNoAssignmentWaitsFailClosed() {
        DriverFixture f = new DriverFixture(); f.useSiteDispatcher = true; f.siteNoStations = true;
        String id = "order-p078-no-station";
        driveP067(f, id);
        assertEquals(OrderState.WAITING, f.persisted(id).state(), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatch_wait:BLOCKED")), f.evidence.toString());
        assertTrue(f.calls.stream().noneMatch("dispatch"::equals));
        assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("advance:")));
        assertTrue(f.calls.stream().noneMatch(s -> s.startsWith("completed")));
    }
    @Test void realP066ConfirmedLoadConfigureStartWaitCollectDrivesCompletionUsingCollectReceipt() {
        DriverFixture f = new DriverFixture(); P066Harness h = new P066Harness();
        f.p066Executor = h.executor(); f.p066Recipe = h.recipe; f.p066Configuration = h.desired; f.p067Strict = true;
        String id = "order-p066-confirmed-chain";
        driveP067(f, id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        assertEquals(List.of("LOAD", "CONFIGURE", "START", "COLLECT"), h.performed, "WAIT is read-only and never actuates");
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("p066_action:WAIT:CONFIRMED")), f.evidence.toString());
        assertTrue(h.configuration.equals(h.desired));
        assertEquals(List.of("progress:5"), f.lifecycleCalls.stream().filter(s -> s.startsWith("progress:")).toList());
        assertEquals(1, f.lifecycleCalls.stream().filter("completed:5"::equals).count());
        DriverPersistence.Record saved = f.persistence.load(id).orElseThrow();
        assertEquals(1, saved.receipts().size(), "P066 collect receipt recorded once");
        assertEquals(ReceiptKind.COLLECT, saved.receipts().get(0).kind());
        assertEquals(5, saved.receipts().get(0).observed());
        assertTrue(f.calls.stream().filter("dispatch"::equals).count() == 1);
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("p066_action:COLLECT:CONFIRMED:receipts=1")), f.evidence.toString());
        int calls = f.calls.size(), rev = f.lifecycleCalls.size(); f.tick(id);
        assertEquals(calls, f.calls.size()); assertEquals(rev, f.lifecycleCalls.size(), "terminal P066 run never replays");
    }
    @Test void realP066PartialLoadAdvancesButShortfallStopsBeforeStartAndUnconfirmedNeverReplays() {
        DriverFixture partial = new DriverFixture(); P066Harness ph = new P066Harness(); ph.sourceUnits = 1;
        partial.p066Executor = ph.executor(); partial.p066Recipe = ph.recipe; partial.p066Configuration = ph.desired;
        String pid = "order-p066-partial-load";
        driveP067(partial, pid);
        assertEquals(OrderState.NEEDS_ATTENTION, partial.persisted(pid).state(), partial.evidence.toString());
        assertTrue(ph.performed.contains("LOAD") && ph.performed.contains("CONFIGURE"), ph.performed.toString());
        assertTrue(partial.evidence.stream().anyMatch(s -> s.contains("p066_action:LOAD:PARTIAL")), partial.evidence.toString());
        assertTrue(partial.evidence.stream().anyMatch(s -> s.contains("p066_action:START:FAILED")), partial.evidence.toString());
        assertTrue(partial.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        assertTrue(partial.persistence.load(pid).orElseThrow().receipts().isEmpty());

        DriverFixture unknown = new DriverFixture(); P066Harness uh = new P066Harness(); uh.uncertainLoad = true;
        unknown.p066Executor = uh.executor(); unknown.p066Recipe = uh.recipe; unknown.p066Configuration = uh.desired;
        String uid = "order-p066-unconfirmed-load";
        driveP067(unknown, uid);
        assertEquals(OrderState.NEEDS_ATTENTION, unknown.persisted(uid).state(), unknown.evidence.toString());
        assertEquals(List.of("LOAD"), uh.performed, "UNCONFIRMED LOAD is never retried or advanced");
        assertTrue(unknown.evidence.stream().anyMatch(s -> s.contains("p066_action:LOAD:UNCONFIRMED")), unknown.evidence.toString());
        assertTrue(unknown.evidence.stream().anyMatch(s -> s.contains("p066_action_unconfirmed_no_replay")), unknown.evidence.toString());
        assertTrue(unknown.calls.stream().noneMatch(s -> s.startsWith("advance:")));
        assertTrue(unknown.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
    }
    @Test void realP078SiteDispatcherAssignsDistinctStationsForParallelStagesWithoutReusingBusyStation() {
        DriverFixture f = new DriverFixture(); f.useSiteDispatcher = true; f.twoStages = true;
        String id = "order-p078-success";
        driveP067(f, id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size());
        assertEquals(Set.of("s-first", "s-second"), prepares.stream().map(MachineRun::stationId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1L, prepares.stream().map(MachineRun::startedTick).distinct().count(), "both ready stages dispatch in same tick on distinct selected stations");
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatcher_assignment:s-first")), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatcher_assignment:s-second")), f.evidence.toString());
        assertTrue(f.calls.stream().noneMatch("dispatch"::equals), "successful dispatch must come from real P078, not neutral stub");
        assertEquals(1, f.lifecycleCalls.stream().filter("completed:5"::equals).count());
    }
    @Test void ae2SubmitOncePollsReadOnlyAndCompletesOnlyAfterConfirmedNeverResubmits() {
        DriverFixture f = new DriverFixture(); RecordingAe2Port fake = new RecordingAe2Port(); String id = "order-ae2";
        Ae2Request draft = new Ae2Request("ae2-1", id, "stage-0", null, Ae2RequestKind.WITHDRAW_EXISTING,
                "grid-a", "terminal-a", DriverFixture.STONE.canonical(), 5, 0, Ae2RequestState.DRAFT, 0L, "host-draft");
        f.ae2Drafts.put(f.stage, draft);
        f.wiring.withPorts(null, fake, null, null);
        for (int i = 0; i < 16; i++) { f.clock++; f.tick(id); }
        assertEquals(1, fake.submits);
        assertTrue(fake.polls > 0);
        assertEquals(Ae2RequestState.DRAFT, fake.draft.state());
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        fake.hidden = true; f.clock++; f.tick(id);
        assertEquals(1, fake.submits, "unknown poll never resubmits");
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        fake.hidden = false;
        fake.set(Ae2RequestState.CONFIRMED, 5); f.clock++; f.tick(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        assertEquals(1, fake.submits);
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("ae2_submitted:ae2-1:SUBMITTED")), f.evidence.toString());
        int polled = fake.polls; f.tick(id);
        assertEquals(polled, fake.polls, "terminal order no longer polls");
        assertTrue(f.evidence.stream().noneMatch(s -> s.toLowerCase().contains("cancel")), "only submit/poll API exists and is used");
    }
    @Test void lpOrderOncePartialConfirmedUnknownThenFulfilledAndStaleNeverResubmitsOrDeletes() {
        GridPos table = new GridPos(0, 0, 0);
        DriverFixture f = new DriverFixture(); RecordingLpPort fake = new RecordingLpPort(); String id = "order-lp";
        LpOrder draft = new LpOrder("lp-1", "world", "player", DriverFixture.STONE.canonical(), 5, table,
                LpOrderState.RECORDED, 0L, 0L, "orders/lp-1.order");
        f.lpDrafts.put(f.stage, draft);
        f.wiring.withPorts(null, null, fake, null);
        for (int i = 0; i < 16; i++) { f.clock++; f.tick(id); }
        assertEquals(1, fake.submits);
        assertTrue(fake.polls > 0);
        assertEquals("orders/lp-1.order", fake.draft.orderFileRef());
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        fake.hidden = true; f.clock++; f.tick(id);
        assertEquals(1, fake.submits, "unknown LP poll never resubmits");
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        fake.hidden = false;
        fake.set(LpOrderState.PARTIAL, 2); f.clock++; f.tick(id);
        assertEquals(1, fake.submits);
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state(), "PARTIAL LP order is not FULFILLED");
        assertTrue(f.evidence.stream().noneMatch(s -> s.toLowerCase().contains("delete") || s.toLowerCase().contains("cancel")));
        fake.set(LpOrderState.FULFILLED, 0); f.clock++; f.tick(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        assertEquals(1, fake.submits);
        f.lpDrafts.clear();
        DriverFixture failed = new DriverFixture(); RecordingLpPort bad = new RecordingLpPort(); String bid = "order-lp-stale";
        failed.lpDrafts.put(failed.stage, new LpOrder("lp-2", "world", "player", DriverFixture.STONE.canonical(), 5, table,
                LpOrderState.RECORDED, 0L, 0L, "orders/lp-2.order"));
        failed.wiring.withPorts(null, null, bad, null);
        for (int i = 0; i < 16; i++) { failed.clock++; failed.tick(bid); }
        bad.set(LpOrderState.STALE, 5); failed.clock++; failed.tick(bid);
        assertEquals(OrderState.NEEDS_ATTENTION, failed.persisted(bid).state(), failed.evidence.toString());
        assertEquals(1, bad.submits, "STALE/terminal LP order is never resubmitted or deleted");
        assertTrue(failed.evidence.stream().anyMatch(s -> s.contains("lp_order_STALE")), failed.evidence.toString());
        int polls = bad.polls; failed.tick(bid); assertEquals(polls, bad.polls, "attention terminal stops polling");
    }
    @Test void externalPortsMissingFailClosedBeforeDispatch() {
        for (String kind : List.of("ae2", "lp")) {
            DriverFixture f = new DriverFixture(); String id = "order-missing-" + kind;
            if (kind.equals("ae2")) f.ae2Drafts.put(f.stage, new Ae2Request("ae2-x", id, "stage-0", null,
                    Ae2RequestKind.CRAFT_REQUEST, "grid", "terminal", DriverFixture.STONE.canonical(), 1, 0,
                    Ae2RequestState.DRAFT, 0L, "draft"));
            else f.lpDrafts.put(f.stage, new LpOrder("lp-x", "world", "player", DriverFixture.STONE.canonical(), 1,
                    new GridPos(0, 0, 0), LpOrderState.RECORDED, 0L, 0L, "orders/lp-x.order"));
            driveP067(f, id);
            assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
            assertTrue(f.evidence.stream().anyMatch(s -> kind.equals("ae2") ? s.contains("ae2_port_missing")
                    : s.contains("lp_port_missing")), f.evidence.toString());
            assertTrue(f.seen.isEmpty());
            assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        }
    }
    @Test void cancelSafelyFinishesAllActiveSlicesCollectsEachOnceAndReportsTruthfully() {
        DriverFixture f = new DriverFixture(); String id = "order-cancel-multi";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 2, Map.of(DriverFixture.STONE, 4),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 1; f.machineSlotCapacity = 1; f.rotatingStations = true; f.scaledReceipts = true;
        for (int i = 0; i < 20 && f.seen.stream().filter(r -> r.phase() == MachinePhase.WAIT).count() < 2; i++) {
            f.clock++; f.tick(id);
        }
        assertEquals(2, f.seen.stream().filter(r -> r.phase() == MachinePhase.WAIT).map(MachineRun::runId).distinct().count(),
                f.calls.toString());
        CancelReport report = f.driver.cancel(id);
        assertTrue(report.recoveryRequired());
        assertEquals(2, report.machineLeftovers().size());
        assertTrue(report.machineLeftovers().containsAll(f.seen.stream().filter(r -> r.phase() == MachinePhase.WAIT).map(MachineRun::runId).toList()));
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state());
        int dispatchBefore = (int) f.calls.stream().filter("dispatch"::equals).count();
        int submitBefore = (int) f.calls.stream().filter("submit"::equals).count();
        int advancesBefore = (int) f.calls.stream().filter(s -> s.startsWith("advance:")).count();
        for (int i = 0; i < 20; i++) { f.clock++; f.tick(id); }
        assertEquals(dispatchBefore, f.calls.stream().filter("dispatch"::equals).count(), "cancel halts new dispatch");
        assertEquals(submitBefore, f.calls.stream().filter("submit"::equals).count(), "cancel never new-submits");
        assertEquals(advancesBefore, f.calls.stream().filter(s -> s.startsWith("advance:")).count(), "only finishSafely used after cancel");
        assertEquals(2, f.calls.stream().filter("finish:COLLECT"::equals).count(), "each active slice safely finishes");
        assertEquals(2, f.calls.stream().filter("finish:DRAIN"::equals).count());
        assertEquals(2, f.calls.stream().filter("finish:RELEASE"::equals).count());
        assertEquals(2, f.calls.stream().filter("collect"::equals).count(), "each slice collected exactly once");
        assertEquals(2, f.persistence.load(id).orElseThrow().receipts().size());
        assertEquals(2, f.persisted(id).confirmedProduced());
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed") || s.startsWith("progress")));
        CancelReport settled = f.driver.lastCancelReport(id);
        assertFalse(settled.recoveryRequired());
        assertTrue(settled.machineLeftovers().isEmpty());
        int calls = f.calls.size(); f.clock++; f.tick(id);
        assertEquals(calls, f.calls.size(), "settled cancel never replays/acts");
    }
    @Test void cancelWithPendingAe2OnlyPollsExistingNeverResubmitsOrCompletesAndReportsOutstanding() {
        DriverFixture f = new DriverFixture(); String id = "order-cancel-ae2"; RecordingAe2Port fake = new RecordingAe2Port();
        f.ae2Drafts.put(f.stage, new Ae2Request("ae2-cancel", id, "stage-0", null, Ae2RequestKind.WITHDRAW_EXISTING,
                "grid", "terminal", DriverFixture.STONE.canonical(), 5, 0, Ae2RequestState.DRAFT, 0L, "draft"));
        f.wiring.withPorts(null, fake, null, null);
        for (int i = 0; i < 16; i++) { f.clock++; f.tick(id); }
        assertEquals(1, fake.submits);
        CancelReport report = f.driver.cancel(id);
        assertTrue(report.recoveryRequired());
        assertTrue(report.outstandingOrders().contains("ae2:ae2-cancel"), report.toString());
        assertTrue(report.inFlightUnconfirmed().isEmpty());
        int polls = fake.polls;
        for (int i = 0; i < 4; i++) { f.clock++; f.tick(id); }
        assertEquals(1, fake.submits, "cancel never resubmits AE2");
        assertTrue(fake.polls > polls, "existing AE2 request is only polled read-only");
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state());
        fake.set(Ae2RequestState.CONFIRMED, 5); f.clock++; f.tick(id);
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state(), "cancel remains recovery/attention, never auto-completes");
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        assertEquals(1, fake.submits);
    }
    @Test void materialReplanUsesRealPlanServiceOnceKeepsConfirmedEvidenceAndIgnoresRepeatedDemand() {
        DriverFixture f = new DriverFixture(); String id = "order-material-replan";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 2, Map.of(DriverFixture.STONE, 4),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 1; f.machineSlotCapacity = 1; f.rotatingStations = false; f.scaledReceipts = true;
        for (int i = 0; i < 30; i++) {
            f.clock++; f.tick(id);
            if (f.persistence.load(id).isPresent() && f.persisted(id).confirmedProduced() > 0) break;
        }
        int confirmedBefore = f.persisted(id).confirmedProduced();
        assertEquals(1, confirmedBefore, f.calls.toString());
        assertEquals(OrderState.RUNNING, f.persisted(id).state());
        String oldReceipt = f.persistence.load(id).orElseThrow().receipts().get(0).receiptId();
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 5, Map.of(DriverFixture.STONE, 10),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.replanNeed = DriverMachinePort.ReplanNeed.MATERIAL_GAP; f.replanNeedId = "material-event-1";
        f.clock++; f.tick(id);
        assertEquals(2, f.calls.stream().filter("submit"::equals).count(), "preview+submit fresh plan via real PlanService");
        assertEquals(2, f.persisted(id).planGeneration());
        assertEquals(1, f.persisted(id).confirmedProduced(), "confirmed output is retained exactly once across replan");
        assertTrue(f.persistence.load(id).orElseThrow().receipts().stream().anyMatch(r -> r.receiptId().equals(oldReceipt)));
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("material_replan_material_gap")), f.evidence.toString());
        for (int i = 0; i < 3; i++) { f.clock++; f.tick(id); }
        assertEquals(2, f.calls.stream().filter("submit"::equals).count(), "same repeated signal id never triggers a second replan");
        f.replanNeed = null;
        for (int i = 0; i < 250 && f.persisted(id).state() != OrderState.COMPLETED
                && f.persisted(id).state() != OrderState.NEEDS_ATTENTION; i++) { f.clock++; f.tick(id); }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        assertEquals(5, f.persisted(id).confirmedProduced());
        var receipts = f.persistence.load(id).orElseThrow().receipts();
        assertEquals(6, receipts.size(), "old confirmed receipt retained plus five new slice receipts");
        assertEquals(6, receipts.stream().map(DriverPersistence.ReceiptRef::receiptId).distinct().count());
        assertTrue(receipts.stream().anyMatch(r -> r.receiptId().equals(oldReceipt)));
        assertTrue(f.seen.stream().allMatch(r -> r.runId().contains(id + ":0:2:")) || f.seen.stream().filter(r -> r.phase()==MachinePhase.PREPARE).anyMatch(r -> r.runId().contains(id + ":0:2:")),
                "fresh generation has fresh run ids");
    }
    @Test void localTopUpEightOrderTenMaterialTwelveBudgetsStopWith016NoShortageProofClaimed() {
        int[] limits = {8, 10, 12};
        DriverMachinePort.ReplanNeed[] needs = {DriverMachinePort.ReplanNeed.PROBABILITY_UNDERPRODUCTION,
                DriverMachinePort.ReplanNeed.STATION_CHANGED, DriverMachinePort.ReplanNeed.MATERIAL_GAP};
        String[] exhaustion = {"local_topup_budget_exhausted", "replan_budget_exhausted", "material_replan_budget_exhausted"};
        for (int c = 0; c < limits.length; c++) {
            DriverFixture f = new DriverFixture(); String id = "order-budget-" + c;
            f.tick(id);
            assertEquals(1, f.calls.stream().filter("submit"::equals).count());
            for (int n = 1; n <= limits[c]; n++) {
                f.replanNeed = needs[c]; f.replanNeedId = id + "-event-" + n; f.clock++; f.tick(id);
                assertEquals(n + 1, f.calls.stream().filter("submit"::equals).count(), needs[c] + " n=" + n);
                assertEquals(OrderState.RUNNING, f.persisted(id).state());
            }
            f.replanNeed = needs[c]; f.replanNeedId = id + "-event-over"; f.clock++; f.tick(id);
            assertEquals(limits[c] + 1, f.calls.stream().filter("submit"::equals).count(), "no submit after exhausted budget");
            assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
            String exhausted = exhaustion[c];
            assertTrue(f.evidence.stream().anyMatch(s -> s.contains("RTS-EXEC-016") && s.contains(exhausted)), f.evidence.toString());
            assertTrue(f.evidence.stream().noneMatch(s -> s.toLowerCase().contains("shortageproof")), "budget exhaustion is not a shortage proof");
            assertEquals(0, f.persisted(id).confirmedProduced());
        }
    }
    @Test void realP066BlockedCollectAndStaleLoadAreExplicitAttentionWithoutPhaseAdvanceOrReplay() {
        DriverFixture blocked = new DriverFixture(); P066Harness bh = new P066Harness(); bh.blockAfterStart = true;
        blocked.p066Executor = bh.executor(); blocked.p066Recipe = bh.recipe; blocked.p066Configuration = bh.desired;
        String bid = "order-p066-blocked";
        driveP067(blocked, bid);
        assertEquals(OrderState.NEEDS_ATTENTION, blocked.persisted(bid).state(), blocked.evidence.toString());
        assertTrue(blocked.evidence.stream().anyMatch(s -> s.contains("p066_action:COLLECT:BLOCKED")), blocked.evidence.toString());
        assertTrue(blocked.evidence.stream().anyMatch(s -> s.contains("p066_action_BLOCKED")), blocked.evidence.toString());
        assertTrue(blocked.calls.stream().noneMatch(s -> s.startsWith("completed")));
        assertTrue(blocked.persistence.load(bid).orElseThrow().receipts().isEmpty());
        int blockedCalls = blocked.calls.size(); blocked.tick(bid);
        assertEquals(blockedCalls, blocked.calls.size(), "BLOCKED attention never retries/replays action");

        DriverFixture stale = new DriverFixture(); P066Harness sh = new P066Harness(); sh.loadStale = true;
        stale.p066Executor = sh.executor(); stale.p066Recipe = sh.recipe; stale.p066Configuration = sh.desired;
        String sid = "order-p066-stale";
        driveP067(stale, sid);
        assertEquals(OrderState.NEEDS_ATTENTION, stale.persisted(sid).state(), stale.evidence.toString());
        assertTrue(stale.evidence.stream().anyMatch(s -> s.contains("p066_action:LOAD:FAILED")), stale.evidence.toString());
        assertTrue(stale.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-010")), stale.evidence.toString());
        assertTrue(sh.performed.stream().noneMatch(k -> !k.equals("LOAD")), "STALE LOAD never advances to CONFIGURE/START");
        assertTrue(stale.calls.stream().noneMatch(s -> s.startsWith("completed")));
        assertTrue(stale.persistence.load(sid).orElseThrow().receipts().isEmpty());
    }
    @Test void p078SuccessAndP068SharedClaimPortexclusionAreCoordinatedWithoutBypass() {
        DriverFixture f = new DriverFixture(); f.useSiteDispatcher = true; f.twoStages = true;
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 1, Map.of(DriverFixture.STONE, 2),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.stage2 = new PlanStage(1, "stage-1", new RecipeId("minecraft:stone"), 1, Map.of(DriverFixture.STONE, 2),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        SharedGroup group = new SharedGroup("group-shared-site", SharedKind.INPUT_ITEM,
                Set.of("s-first", "s-second"), Set.of("in-port"), 1, null, "minecraft:stone");
        f.sharedGroups.put(f.stage, group); f.sharedGroups.put(f.stage2, group);
        String id = "order-p078-p068-joint";
        f.sharedInputEvidence.put(f.stage, new DriverMachinePort.SharedInputEvidence("minecraft:stone",
                List.of(new SharedInputMerger.Contribution(id, 0, 2)), 10));
        f.sharedInputEvidence.put(f.stage2, new DriverMachinePort.SharedInputEvidence("minecraft:stone",
                List.of(new SharedInputMerger.Contribution(id, 1, 2)), 10));
        PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 1L);
        f.wiring.withPortClaims(scheduler);
        for (int i = 0; i < 120; i++) {
            f.clock++; f.tick(id);
            if (f.persistence.load(id).isPresent() && (f.persisted(id).state() == OrderState.COMPLETED
                    || f.persisted(id).state() == OrderState.NEEDS_ATTENTION)) break;
        }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size());
        assertEquals(2L, prepares.stream().map(MachineRun::startedTick).distinct().count(),
                "one shared port claim means the two stages never start concurrently");
        assertEquals("s-first", prepares.get(0).stationId());
        assertTrue(prepares.get(1).startedTick() > prepares.get(0).startedTick());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("shared_claim_wait")), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatcher_assignment:s-first")), f.evidence.toString());
        assertTrue(scheduler.heldBy("group-shared-site").isEmpty());
        assertTrue(scheduler.occupiedPorts().isEmpty());
        assertEquals(2, scheduler.inputMerger().feeds().size(), "one physical feed per stage, each merged once");
        assertEquals(4, scheduler.inputMerger().attributedTo(id, 0) + scheduler.inputMerger().attributedTo(id, 1));
    }
    @Test void stalePlanPreviewAfterReplanIsNotAdoptedAndOldGenerationIsNeverRedispatched() {
        DriverFixture f = new DriverFixture(); String id = "order-stale-old-generation";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 2, Map.of(DriverFixture.STONE, 4),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        f.batchQuantum = 1; f.machineSlotCapacity = 1; f.rotatingStations = false; f.scaledReceipts = true;
        for (int i = 0; i < 30; i++) { f.clock++; f.tick(id); if (f.persisted(id).confirmedProduced() > 0) break; }
        int oldPreparesBefore = (int) f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).count();
        f.previewStatus = PlanStatus.STALE;
        f.replanNeed = DriverMachinePort.ReplanNeed.MATERIAL_GAP; f.replanNeedId = "stale-plan-demand";
        f.clock++; f.tick(id);
        assertEquals(OrderState.WAITING, f.persisted(id).state(), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("plan_stale")), f.evidence.toString());
        int oldPreparesAfter = (int) f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).count();
        assertEquals(oldPreparesBefore, oldPreparesAfter, "STALE preview never re-dispatches old generation runs");
        int submits = (int) f.calls.stream().filter("submit"::equals).count();
        for (int i = 0; i < 6; i++) { f.clock++; f.tick(id); }
        assertEquals(submits, f.calls.stream().filter("submit"::equals).count(), "STALE preview is not adopted as executable plan");
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
    }
    @Test void ae2WindowInterruptedKeepsPollingAndPartialContinuesOnceWithoutResubmit() {
        DriverFixture f = new DriverFixture(); RecordingAe2Port fake = new RecordingAe2Port(); String id = "order-ae2-hotfix";
        f.ae2Drafts.put(f.stage, new Ae2Request("ae2-1", id, "stage-0", null, Ae2RequestKind.WITHDRAW_EXISTING,
                "grid", "terminal", DriverFixture.STONE.canonical(), 5, 0, Ae2RequestState.DRAFT, 0L, "draft"));
        f.wiring.withPorts(null, fake, null, null);
        for (int i = 0; i < 16; i++) { f.clock++; f.tick(id); }
        int polls = fake.polls;
        fake.set(Ae2RequestState.WINDOW_INTERRUPTED, 0); f.clock++; f.tick(id);
        assertNotEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
        assertTrue(fake.polls > polls, "WINDOW_INTERRUPTED is polled again like P071 pollInFlight");
        assertTrue(f.evidence.stream().noneMatch(s -> s.contains("ae2_request_WINDOW_INTERRUPTED")), f.evidence.toString());
        fake.set(Ae2RequestState.CONFIRMED, 5); f.clock++; f.tick(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());

        DriverFixture c = new DriverFixture(); RecordingAe2Port cf = new RecordingAe2Port(); String cid = "order-ae2-continuation";
        c.ae2Drafts.put(c.stage, new Ae2Request("ae2-1", cid, "stage-0", null, Ae2RequestKind.WITHDRAW_EXISTING,
                "grid", "terminal", DriverFixture.STONE.canonical(), 5, 0, Ae2RequestState.DRAFT, 0L, "draft"));
        List<String> continued = new ArrayList<>();
        c.wiring.withPorts(null, cf, null, null).withAe2Continuation((originalId, nextId, terminalRef, automatic) -> {
            continued.add(originalId + "->" + nextId + ":" + automatic + ":" + terminalRef);
            Ae2Request next = new Ae2Request(nextId, cid, "stage-0", originalId, Ae2RequestKind.WITHDRAW_EXISTING,
                    "grid", terminalRef, DriverFixture.STONE.canonical(), 3, 0, Ae2RequestState.SUBMITTED, 1L, "continued");
            cf.current = next;
            return Optional.of(next);
        });
        for (int i = 0; i < 16; i++) { c.clock++; c.tick(cid); }
        cf.set(Ae2RequestState.PARTIAL, 2); c.clock++; c.tick(cid); c.clock++; c.tick(cid);
        assertEquals(List.of("ae2-1->ae2-1.r:true:terminal"), continued, c.evidence.toString());
        assertEquals(1, cf.submits, "continuation never resubmits original AE2 request");
        assertNotEquals(OrderState.NEEDS_ATTENTION, c.persisted(cid).state(), c.evidence.toString());
        assertNotEquals(OrderState.COMPLETED, c.persisted(cid).state());
        cf.set(Ae2RequestState.CONFIRMED, 3); c.clock++; c.tick(cid);
        assertEquals(OrderState.COMPLETED, c.persisted(cid).state(), c.evidence.toString());

        DriverFixture n = new DriverFixture(); RecordingAe2Port nf = new RecordingAe2Port(); String nid = "order-ae2-partial-no-continuation";
        n.ae2Drafts.put(n.stage, new Ae2Request("ae2-1", nid, "stage-0", null, Ae2RequestKind.CRAFT_REQUEST,
                "grid", "terminal", DriverFixture.STONE.canonical(), 5, 0, Ae2RequestState.DRAFT, 0L, "draft"));
        n.wiring.withPorts(null, nf, null, null);
        for (int i = 0; i < 16; i++) { n.clock++; n.tick(nid); }
        nf.set(Ae2RequestState.PARTIAL, 2); n.clock++; n.tick(nid); int nPolls = nf.polls; n.clock++; n.tick(nid);
        assertEquals(OrderState.NEEDS_ATTENTION, n.persisted(nid).state(), n.evidence.toString());
        assertTrue(n.evidence.stream().anyMatch(s -> s.contains("ae2_continuation_unavailable")), n.evidence.toString());
        assertEquals(nPolls, nf.polls, "PARTIAL without host continuation fails closed instead of polling forever");
    }
    @Test void lpOutstandingSubmitReturningRecordedFailsClosedWithoutPollingUnregisteredOrder() {
        DriverFixture f = new DriverFixture(); RecordingLpPort fake = new RecordingLpPort(); fake.rejectOutstanding = true;
        String id = "order-lp-outstanding-hotfix"; GridPos table = new GridPos(0, 0, 0);
        f.lpDrafts.put(f.stage, new LpOrder("lp-1", "world", "player", DriverFixture.STONE.canonical(), 5, table,
                LpOrderState.RECORDED, 0L, 0L, "orders/lp-1.order"));
        f.wiring.withPorts(null, null, fake, null);
        for (int i = 0; i < 8; i++) { f.clock++; f.tick(id); }
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state(), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("RTS-EXEC-023") && s.contains("lp_submit_outstanding_unregistered")), f.evidence.toString());
        assertEquals(0, fake.polls, "unregistered RECORDED draft is never polled");
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        int polls = fake.polls; f.clock++; f.tick(id); assertEquals(polls, fake.polls);
    }
    @Test void p078MultipleAssignmentsBuildMatchingParallelSlicesPerStationBatchCount() {
        DriverFixture f = new DriverFixture(); f.useSiteDispatcher = true;
        String id = "order-p078-multi-assignment";
        f.stage = new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), 4, Map.of(DriverFixture.STONE, 8),
                Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        driveP067(f, id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
        List<MachineRun> prepares = f.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).toList();
        assertEquals(2, prepares.size(), "one MachineRun per SiteDispatcher assignment");
        assertEquals(Set.of(2), prepares.stream().map(MachineRun::batches).collect(java.util.stream.Collectors.toSet()));
        assertEquals(Set.of("s-first", "s-second"), prepares.stream().map(MachineRun::stationId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1L, prepares.stream().map(MachineRun::startedTick).distinct().count(), "assigned stations run in parallel");
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatcher_assignment:s-first:batches=2")), f.evidence.toString());
        assertTrue(f.evidence.stream().anyMatch(s -> s.contains("site_dispatcher_assignment:s-second:batches=2")), f.evidence.toString());
        assertTrue(f.calls.stream().noneMatch("dispatch"::equals));
    }
}
