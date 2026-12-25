package com.gtnhrts.rts.automation.production.actions;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class MachineActionTest {
    static final String ORDER = "order-1";
    static final String RUN = "run-1";
    static final String STATION = "station-1";
    static final String STAGE = "stage-a";
    static final String CLAIM_LOAD = "claim-load";
    static final String CLAIM_RUN = "claim-run";
    static final String CLAIM_COLLECT = "claim-collect";
    static final ItemKey ORE = ItemKey.of("test:ore", 0, "");
    static final ItemKey INGOT = ItemKey.of("test:ingot", 0, "");
    static final ItemKey SLAG = ItemKey.of("test:slag", 0, "");
    static final ItemKey EXTRA = ItemKey.of("test:extra", 0, "");
    static final String ORE_KEY = ORE.canonical();
    static final String INGOT_KEY = INGOT.canonical();
    static final String SLAG_KEY = SLAG.canonical();
    static final String EXTRA_KEY = EXTRA.canonical();
    static final String RECIPE_REF = "test:smelt";
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000066");

    static Recipe recipe(boolean withOptional, boolean withFuel) {
        List<Ingredient> inputs = new ArrayList<>();
        inputs.add(new Ingredient(List.of(ORE), List.of(), 2, IngredientUse.CONSUME, 10_000, 1, 0));
        if (withFuel) inputs.add(new Ingredient(List.of(new ItemKey("test:coal", 0, "")), List.of(), 1,
                IngredientUse.CATALYST, 0, 1, 0));
        List<OutputSpec> outputs = new ArrayList<>();
        outputs.add(new OutputSpec(INGOT, null, 1, 10_000, OutputRole.PRIMARY));
        outputs.add(new OutputSpec(SLAG, null, 1, 10_000, OutputRole.EXTRA));
        if (withOptional) outputs.add(new OutputSpec(EXTRA, null, 1, 5_000, OutputRole.EXTRA));
        return new Recipe(RecipeId.parse(RECIPE_REF), "test", RecipeKind.MACHINE, "test:group", inputs, outputs,
                new RecipeConditions(1, 300, false, 2, List.of(), Set.of("test:machine"), true, true),
                withFuel ? new FuelSpec(List.of(new ItemKey("test:fuel", 0, "")), List.of(), 1, 10, false) : null,
                100, Set.of());
    }

    static final class FakeControl implements PlayerControl {
        ControlOwner owner = ControlOwner.AUTO;
        ControlLease lease;
        FakeControl() { lease = new ControlLease(1L, TASK, 1L, 1L); }
        public ControlOwner owner() { return owner; }
        public Reason reason() { return Reason.NONE; }
        public long sinceTick() { return 0L; }
        public boolean canAutoRun() { return owner == ControlOwner.AUTO && lease != null; }
        public PlayerControlState state() {
            return new PlayerControlState(owner, Reason.NONE, 0L, 1L, owner == ControlOwner.AUTO ? lease : null);
        }
        public void requestPlayerOwnership(Reason r, long t) { owner = ControlOwner.PLAYER; lease = null; }
        public void requestPause(Reason r, long t) { owner = ControlOwner.PAUSED; lease = null; }
        public void requestResume(long t) { }
        public void requestEmergencyStop(long t) { owner = ControlOwner.STOPPED; lease = null; }
        public void requestAutoAfterPlayer(long t) { }
        public ControlLease acquireAuto(TaskId id, long t) { return lease; }
        public boolean releaseAuto(ControlLease l, long t) { return true; }
    }

    static final class FakeInteraction implements InteractionPort {
        int calls;
        public InteractionSession open(InteractionTarget target, OpenPolicy policy) { calls++; return null; }
        public WindowSnapshot read(InteractionSession session) { calls++; return null; }
        public ClickReceipt click(InteractionSession session, ClickOp op) { calls++; return null; }
        public CloseReceipt close(InteractionSession session, CloseReason reason) { calls++; return null; }
        public void abortPending(InteractionSession session, String reason) { calls++; }
    }

    static final class FakeStorage implements StorageService, StorageProvider {
        Fixture f;
        FakeStorage(Fixture f) { this.f = f; }
        public StorageSnapshot snapshot(StorageRef ref) { return ref == null ? null : f.source; }
        public Optional<StorageSnapshot> cached(StorageId id) { return Optional.empty(); }
        public StorageProvider providerFor(StorageId id) { return this; }
        public List<StorageRef> knownStorages() { return List.of(); }
        public String providerId() { return "test.storage"; }
        public boolean supports(StorageRef ref) { return true; }
        public StorageSnapshot read(StorageRef ref, long tick) { return snapshot(ref); }
    }

    static final class FakeWorld implements WorldQuery {
        public WorldSnapshot snapshot(com.gtnhrts.rts.api.world.ViewScope scope) { return null; }
        public long revision() { return 1L; }
    }

    static final class FakeActuator implements MachineActionPorts.MachineActuator {
        final Fixture f;
        int calls;
        final List<String> log = new ArrayList<>();
        Function<Call, MachineActionPorts.Actuation> override;
        FakeActuator(Fixture f) { this.f = f; }
        record Call(MachineActionKind kind, MachineActionRequest request, String key, int amount,
                Map<String, String> configuration) { }
        public MachineActionPorts.Actuation perform(MachineActionKind kind, MachineActionRequest request,
                String key, int amount, Map<String, String> configuration) {
            calls++;
            log.add(kind + ":" + key + ":" + amount);
            Call call = new Call(kind, request, key, amount, Map.copyOf(configuration));
            if (override != null) {
                MachineActionPorts.Actuation custom = override.apply(call);
                if (custom != null) return custom;
            }
            switch (kind) {
                case LOAD -> {
                    f.inputs.merge(key, amount, Integer::sum);
                    return MachineActionPorts.Actuation.applied(Map.of(key, amount),
                            ActionEvidence.of("physical", "one_deposit"));
                }
                case CONFIGURE -> {
                    f.configuration = new LinkedHashMap<>(configuration);
                    return MachineActionPorts.Actuation.applied(Map.of(), ActionEvidence.of("configured", "true"));
                }
                case START -> {
                    f.running = true;
                    f.phase = MachinePhase.WAIT;
                    f.recipeRef = request.run().recipeRef();
                    f.recipeMatches = true;
                    return MachineActionPorts.Actuation.applied(Map.of(), ActionEvidence.of("started", "true"));
                }
                case COLLECT -> {
                    int left = Math.max(0, f.outputs.getOrDefault(key, 0) - amount);
                    if (left == 0) f.outputs.remove(key); else f.outputs.put(key, left);
                    return MachineActionPorts.Actuation.applied(Map.of(key, amount),
                            ActionEvidence.of("withdrawn", "true"));
                }
                case WAIT -> throw new AssertionError("WAIT must never actuate");
            }
            return MachineActionPorts.Actuation.rejected(MachineActionExecutor.TRANSITION_ILLEGAL,
                    ActionEvidence.empty());
        }
    }

    static final class Fixture {
        long tick = 10L;
        boolean available = true;
        boolean structureOk = true, maintenanceOk = true, powered = true, cleanroom = false;
        String machineId = "test:machine";
        int tier = 1, heatK = 300, progress = 0;
        MachinePhase phase = MachinePhase.LOAD;
        boolean running = false, recipeMatches = true;
        String recipeRef = RECIPE_REF;
        Map<String, Integer> inputs = new LinkedHashMap<>();
        Map<String, Integer> outputs = new LinkedHashMap<>();
        Set<Integer> availableCircuits = new LinkedHashSet<>(Set.of(2));
        boolean outputCapacityAvailable = true, outputBlocked = false;
        String blocker = "";
        Map<String, String> configuration = new LinkedHashMap<>();
        OutputOwner outputOwner;
        boolean overrideObservedOwner;
        OutputOwner observedOwner;
        Set<String> explicitSharedGroups = new LinkedHashSet<>();
        String lastActionId = "";
        long revision = 1L;
        StorageSnapshot source;
        final FakeControl control = new FakeControl();
        final FakeInteraction interaction = new FakeInteraction();
        final FakeStorage storage = new FakeStorage(this);
        final FakeWorld world = new FakeWorld();
        final FakeActuator actuator = new FakeActuator(this);
        final Map<String, Boolean> cancellation = new HashMap<>();
        Recipe currentRecipe = recipe(false, false);
        int batches = 2;
        Map<String, Integer> baselines = new LinkedHashMap<>();
        List<PortClaim> claims = new ArrayList<>();
        Map<String, String> config = new LinkedHashMap<>(Map.of("circuit", "2", "mode", "auto",
                "facing", "north", "recipe", RECIPE_REF));
        ActionSpecFields specFields = new ActionSpecFields();
        Map<String, Integer> expectedOutputs = new LinkedHashMap<>();
        Map<String, Integer> receivedOutputs = new LinkedHashMap<>();

        static final class ActionSpecFields {
            Map<String, Integer> shares = new LinkedHashMap<>();
            boolean hasSource = true;
            long timeout = 2400L;
            int diagnose = 60, fail = 200;
        }

        Fixture() {
            setSource(100, Confidence.CONFIRMED);
            claims.add(new PortClaim(CLAIM_LOAD, ORDER, 0, "g-load", Set.of("in-item"), ClaimKind.LOAD,
                    ClaimState.HELD, 1L));
            claims.add(new PortClaim(CLAIM_RUN, ORDER, 0, "g-run", Set.of("in-energy"), ClaimKind.RUN,
                    ClaimState.HELD, 1L));
            claims.add(new PortClaim(CLAIM_COLLECT, ORDER, 0, "g-out", Set.of("out-item"), ClaimKind.COLLECT,
                    ClaimState.HELD, 1L));
            expectedOutputs.put(INGOT_KEY, 2 * batches);
            expectedOutputs.put(SLAG_KEY, 2 * batches);
            outputOwner = new OutputOwner(ORDER, 0, CLAIM_COLLECT);
        }

        Fixture withOptionalRecipe() {
            currentRecipe = recipe(true, false);
            expectedOutputs.remove(EXTRA_KEY);
            return this;
        }

        Fixture setSource(long units, Confidence confidence) {
            StorageId id = new StorageId("chest-1");
            List<StorageEntry> entries = new ArrayList<>();
            if (units >= 0) entries.add(new StorageEntry(new SlotRef(id, 0), ORE, units, Unit.COUNT, 4096,
                    Confidence.CONFIRMED, 1L));
            if (units >= 0) {
                for (ItemKey extraKey : List.of(new ItemKey("test:coal", 0, ""),
                        new ItemKey("test:fuel", 0, ""))) {
                    entries.add(new StorageEntry(new SlotRef(id, entries.size()), extraKey, units, Unit.COUNT, 4096,
                            Confidence.CONFIRMED, 1L));
                }
            }
            source = new StorageSnapshot(id, 1L, 1L, Source.values()[0], confidence, entries, List.of());
            return this;
        }

        MachineActionRequest request(String actionId) {
            String runId = RUN;
            String station = STATION;
            List<PortClaim> currentClaims = List.copyOf(claims);
            MachineRun run = new MachineRun(runId, station, currentRecipe.id().canonical(), batches, phase,
                    currentClaims, outputOwner, expectedOutputs, receivedOutputs, Map.of(), 1L);
            StageRun stage = new StageRun(0, STAGE, 1, StageState.LOADING, Optional.of(station),
                    Optional.empty(), Optional.of(run), List.of(), 0);
            MachineActionRequest.ActionSpec spec = new MachineActionRequest.ActionSpec(specFields.shares,
                    config, specFields.hasSource ? new StorageRef(new StorageId("chest-1"), "test.storage") : null,
                    specFields.timeout, specFields.diagnose, specFields.fail);
            return new MachineActionRequest(ORDER, 0, 1, RUN, actionId, run, stage, STATION, STAGE,
                    currentRecipe, batches, currentClaims, tick, tick + 10_000L, baselines,
                    () -> Boolean.TRUE.equals(cancellation.get(actionId)), spec);
        }

        MachineActionPorts ports() {
            return new MachineActionPorts(interaction, storage, storage, world, control, id -> {
                if (!id.equals(STATION)) return Optional.empty();
                return Optional.of(new MachineActionPorts.MachineObservation(id, available, structureOk,
                        maintenanceOk, powered, machineId, tier, heatK, cleanroom, phase, running, recipeRef,
                        recipeMatches, progress, inputs, outputs, availableCircuits, outputCapacityAvailable,
                        outputBlocked, blocker, configuration,
                        overrideObservedOwner ? observedOwner : outputOwner, explicitSharedGroups, lastActionId,
                        revision));
            }, actuator);
        }

        MachineActionExecutor executor() { return new MachineActionExecutor(ports()); }

        MachineActionResult loadOk(String id, int amount) {
            setSource(amount, Confidence.CONFIRMED);
            return executor().execute(MachineActionKind.LOAD, request(id));
        }
    }

    @Test
    void loadDepositsShortfallOnlyRecordsSingleReceiptAndReadsBack() {
        Fixture f = new Fixture();
        f.inputs.put(ORE_KEY, 2);
        MachineActionResult result = f.loadOk("action-load-1", 100);
        assertEquals(ActionOutcome.CONFIRMED, result.outcome(), result.toString());
        assertEquals("", result.code());
        assertEquals("rts.automation.production.actions.confirmed", result.messageKey());
        assertEquals(1, f.actuator.calls);
        assertEquals(List.of("LOAD:" + ORE_KEY + ":2"), f.actuator.log);
        assertEquals(4, f.inputs.get(ORE_KEY));
        assertEquals(1, result.receipts().size());
        Receipt receipt = result.receipts().get(0);
        assertEquals(ReceiptKind.LOAD, receipt.kind());
        assertEquals(2, receipt.expected());
        assertEquals(2, receipt.observed());
        assertEquals(ReceiptStatus.CONFIRMED, receipt.status());
        assertEquals(ORDER + ":0:" + RUN + ":LOAD:" + ORE_KEY, receipt.receiptId());
        assertEquals("2", result.evidence().values().get("alreadyLoaded"));
        assertEquals("4", result.evidence().values().get("planned"));
        assertEquals("2", result.evidence().values().get("loaded"));
        assertEquals(10L, result.observedTick());
        assertEquals(0, f.interaction.calls);
    }

    @Test
    void loadAlreadyLoadedIsReadOnlyConfirmedWithNoReceiptOrActuation() {
        Fixture f = new Fixture();
        f.inputs.put(ORE_KEY, 4);
        MachineActionResult result = f.loadOk("action-load-full", 0);
        assertEquals(ActionOutcome.CONFIRMED, result.outcome());
        assertTrue(result.receipts().isEmpty());
        assertEquals("4", result.evidence().values().get("alreadyLoaded"));
        assertEquals(0, f.actuator.calls, "no extra deposit when every planned key is already loaded");
    }

    @Test
    void loadFuelCatalystAndFluidAlternativesUseWorstCaseBatchesAndFailClosedOnSourceUnknown() {
        Fixture f = new Fixture();
        f.currentRecipe = recipe(false, true);
        MachineActionResult done = f.loadOk("action-load-fuel", 100);
        assertEquals(ActionOutcome.CONFIRMED, done.outcome(), done.toString());
        assertEquals(3, f.actuator.calls);
        String fuelKey = ItemKey.of("test:fuel", 0, "").canonical();
        String coalKey = new ItemKey("test:coal", 0, "").canonical();
        assertEquals(4, f.inputs.get(ORE_KEY));
        assertEquals(2, f.inputs.get(fuelKey));
        assertEquals(2, f.inputs.get(coalKey));
        assertEquals(3, done.receipts().size());
        assertEquals(ReceiptKind.LOAD, done.receipts().get(2).kind());

        Fixture unknown = new Fixture();
        unknown.setSource(100, Confidence.UNKNOWN);
        MachineActionResult pending = unknown.executor().execute(MachineActionKind.LOAD,
                unknown.request("action-load-unknown"));
        assertEquals(ActionOutcome.FAILED, pending.outcome(), pending.toString());
        assertEquals(MachineActionExecutor.RECEIPT_STALE, pending.code());
        assertEquals(0, unknown.actuator.calls);
        assertTrue(pending.receipts().isEmpty());

        Fixture missing = new Fixture();
        missing.source = null;
        MachineActionResult noSource = missing.executor().execute(MachineActionKind.LOAD,
                missing.request("action-load-nosrc"));
        assertEquals(ActionOutcome.FAILED, noSource.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_STALE, noSource.code());
        assertEquals(0, missing.actuator.calls);
    }

    @Test
    void loadConfirmedShortageIsFailed003AndUncertainDepositIs008WithoutSecondCall() {
        Fixture shortage = new Fixture();
        MachineActionResult shortResult = shortage.loadOk("action-load-short", 0);
        assertEquals(ActionOutcome.FAILED, shortResult.outcome());
        assertEquals(MachineActionExecutor.SHORTAGE, shortResult.code());
        assertEquals("rts.automation.production.actions.shortage", shortResult.messageKey());
        assertEquals(0, shortage.actuator.calls);

        Fixture partialSource = new Fixture();
        MachineActionResult partial = partialSource.loadOk("action-load-partial", 1);
        assertEquals(ActionOutcome.PARTIAL, partial.outcome(), partial.toString());
        assertEquals(MachineActionExecutor.RECEIPT_PARTIAL, partial.code());
        assertEquals(1, partialSource.actuator.calls);
        assertEquals(ReceiptStatus.CONFIRMED, partial.receipts().get(0).status());
        assertEquals(1, partialSource.inputs.get(ORE_KEY));
        assertEquals(1, partialSource.inputs.get(ORE_KEY));

        Fixture uncertain = new Fixture();
        uncertain.source = null;
        uncertain.setSource(100, Confidence.CONFIRMED);
        uncertain.actuator.override = c -> MachineActionPorts.Actuation.uncertain(ActionEvidence.of("lost_ack", "true"));
        MachineActionExecutor executor = uncertain.executor();
        MachineActionResult first = executor.execute(MachineActionKind.LOAD, uncertain.request("action-load-uncertain"));
        assertEquals(ActionOutcome.UNCONFIRMED, first.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, first.code());
        assertEquals(ReceiptStatus.UNCONFIRMED, first.receipts().get(0).status());
        assertEquals(1, uncertain.actuator.calls);
        uncertain.tick++;
        MachineActionResult replay = executor.execute(MachineActionKind.LOAD, uncertain.request("action-load-uncertain"));
        assertSame(first, replay, "same actionId returns original cached UNCONFIRMED result");
        assertEquals(1, uncertain.actuator.calls, "uncertain physical action never replayed");
        MachineActionResult reconcile = executor.reconcile(MachineActionKind.LOAD,
                uncertain.request("action-load-uncertain"));
        assertEquals(ActionOutcome.UNCONFIRMED, reconcile.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, reconcile.code());
        assertEquals(1, uncertain.actuator.calls, "reconcile is read-only");
    }

    @Test
    void waitPollsReadOnlyDiagnosesOnceAt60AndResetsOnProgressThenConfirmsDone() {
        Fixture f = new Fixture();
        f.running = true;
        f.phase = MachinePhase.WAIT;
        MachineActionExecutor executor = f.executor();
        for (int i = 0; i < 60; i++) {
            f.tick = 10 + i;
            MachineActionResult polling = executor.execute(MachineActionKind.WAIT, f.request("action-wait-1"));
            assertEquals(ActionOutcome.UNCONFIRMED, polling.outcome(), polling.toString());
            assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, polling.code());
            assertEquals(i == 59, "true".equals(polling.evidence().values().get("diagnostic_idle")),
                    "idle diagnostic only on reaching 60");
        }
        assertEquals(0, f.actuator.calls);
        assertEquals(0, f.interaction.calls);
        f.progress = 10;
        f.tick = 70;
        MachineActionResult progress = executor.execute(MachineActionKind.WAIT, f.request("action-wait-1"));
        assertEquals(ActionOutcome.UNCONFIRMED, progress.outcome());
        assertEquals("0", progress.evidence().values().get("idle_ticks"));
        assertEquals("60", progress.evidence().values().get("waited_ticks"));
        f.phase = MachinePhase.DONE;
        f.running = false;
        f.progress = 100;
        f.tick = 71;
        MachineActionResult confirmed = executor.execute(MachineActionKind.WAIT, f.request("action-wait-1"));
        assertEquals(ActionOutcome.CONFIRMED, confirmed.outcome(), confirmed.toString());
        assertEquals("machine_completed", confirmed.evidence().values().get("observation"));
        assertEquals(0, f.actuator.calls);
        assertTrue(confirmed.receipts().isEmpty(), "WAIT never creates a physical receipt");
        assertTrue(executor.execute(MachineActionKind.WAIT, f.request("action-wait-1")).confirmed());
    }

    @Test
    void waitTimeoutAt2400AndConfirmedBlockedReasonAt200AreNeverRetried() {
        Fixture idle = new Fixture();
        idle.running = true;
        idle.phase = MachinePhase.WAIT;
        idle.specFields.timeout = 2400L;
        MachineActionExecutor ei = idle.executor();
        MachineActionResult result = null;
        for (int i = 0; i <= 2399; i++) {
            idle.tick = i;
            result = ei.execute(MachineActionKind.WAIT, idle.request("wait-timeout"));
            assertEquals(ActionOutcome.UNCONFIRMED, result.outcome(), "tick " + i);
        }
        idle.tick = 2400;
        result = ei.execute(MachineActionKind.WAIT, idle.request("wait-timeout"));
        assertEquals(ActionOutcome.FAILED, result.outcome());
        assertEquals(MachineActionExecutor.WAIT_TIMEOUT, result.code());
        assertEquals("2400", result.evidence().values().get("waited_ticks"));
        assertEquals(0, idle.actuator.calls);
        idle.tick = 2401;
        assertEquals(ActionOutcome.FAILED, ei.execute(MachineActionKind.WAIT, idle.request("wait-timeout")).outcome());

        Fixture blocked = new Fixture();
        blocked.running = true;
        blocked.phase = MachinePhase.WAIT;
        blocked.blocker = "output_full";
        MachineActionExecutor eb = blocked.executor();
        MachineActionResult waiting = null;
        for (int i = 0; i <= 199; i++) {
            blocked.tick = i;
            waiting = eb.execute(MachineActionKind.WAIT, blocked.request("wait-blocked"));
            assertEquals(i == 199 ? ActionOutcome.FAILED : ActionOutcome.UNCONFIRMED, waiting.outcome(),
                    "tick " + i);
        }
        assertEquals(MachineActionExecutor.OUTPUT_INCOMPLETE, waiting.code());
        assertEquals("output_full", waiting.evidence().values().get("reason"));
        assertEquals(0, blocked.actuator.calls);
    }

    @Test
    void configureNormalAlreadyConfiguredMismatchAndMissingCircuitFailures() {
        Fixture normal = new Fixture();
        MachineActionResult configured = normal.executor().execute(MachineActionKind.CONFIGURE,
                normal.request("configure-1"));
        assertEquals(ActionOutcome.CONFIRMED, configured.outcome(), configured.toString());
        assertEquals(1, normal.actuator.calls);
        assertEquals(1, configured.receipts().size());
        assertEquals(ReceiptKind.CONFIGURE, configured.receipts().get(0).kind());
        assertEquals("2", normal.configuration.get("circuit"));
        assertEquals("true", configured.evidence().values().get("circuit_not_consumed"));

        Fixture already = new Fixture();
        already.configuration = new LinkedHashMap<>(already.config);
        MachineActionResult noop = already.executor().execute(MachineActionKind.CONFIGURE,
                already.request("configure-already"));
        assertEquals(ActionOutcome.CONFIRMED, noop.outcome());
        assertEquals("true", noop.evidence().values().get("alreadyConfigured"));
        assertEquals(0, already.actuator.calls);
        assertTrue(noop.receipts().isEmpty());

        Fixture missing = new Fixture();
        missing.configuration = new LinkedHashMap<>(Map.of("circuit", "2", "mode", "manual",
                "facing", "north", "recipe", RECIPE_REF));
        missing.availableCircuits.clear();
        MachineActionResult noCircuit = missing.executor().execute(MachineActionKind.CONFIGURE,
                missing.request("configure-missing-circuit"));
        assertEquals(ActionOutcome.FAILED, noCircuit.outcome());
        assertEquals(MachineActionExecutor.SHORTAGE, noCircuit.code());
        assertEquals(0, missing.actuator.calls);

        Fixture mismatch = new Fixture();
        mismatch.config = new LinkedHashMap<>(Map.of("circuit", "3", "mode", "auto",
                "facing", "north", "recipe", RECIPE_REF));
        MachineActionResult wrongCircuit = mismatch.executor().execute(MachineActionKind.CONFIGURE,
                mismatch.request("configure-wrong-circuit"));
        assertEquals(ActionOutcome.FAILED, wrongCircuit.outcome());
        assertEquals(MachineActionExecutor.STATION_UNAVAILABLE, wrongCircuit.code());
        assertEquals(0, mismatch.actuator.calls);
    }

    @Test
    void startConfirmsRunningThenAlreadyRunningWithoutSecondClickAndRejectsConfigOrInputMismatch() {
        Fixture normal = new Fixture();
        normal.inputs.put(ORE_KEY, 4);
        normal.configuration = new LinkedHashMap<>(normal.config);
        MachineActionResult started = normal.executor().execute(MachineActionKind.START, normal.request("start-1"));
        assertEquals(ActionOutcome.CONFIRMED, started.outcome(), started.toString());
        assertEquals("false", started.evidence().values().get("alreadyRunning"));
        assertEquals(1, normal.actuator.calls);
        assertEquals(List.of("START:" + RECIPE_REF + ":1"), normal.actuator.log);
        assertTrue(normal.running);
        assertEquals(ReceiptKind.START, started.receipts().get(0).kind());
        MachineActionResult already = normal.executor().execute(MachineActionKind.START, normal.request("start-2"));
        assertEquals(ActionOutcome.CONFIRMED, already.outcome());
        assertEquals("true", already.evidence().values().get("alreadyRunning"));
        assertEquals(1, normal.actuator.calls, "already running never clicks again");

        Fixture missingInput = new Fixture();
        missingInput.configuration = new LinkedHashMap<>(missingInput.config);
        MachineActionResult noInput = missingInput.executor().execute(MachineActionKind.START,
                missingInput.request("start-missing-input"));
        assertEquals(ActionOutcome.FAILED, noInput.outcome());
        assertEquals(MachineActionExecutor.SHORTAGE, noInput.code());
        assertEquals(0, missingInput.actuator.calls);

        Fixture wrongConfig = new Fixture();
        wrongConfig.inputs.put(ORE_KEY, 4);
        wrongConfig.configuration = new LinkedHashMap<>(Map.of("circuit", "2", "mode", "manual",
                "facing", "north", "recipe", RECIPE_REF));
        MachineActionResult mismatch = wrongConfig.executor().execute(MachineActionKind.START,
                wrongConfig.request("start-wrong-config"));
        assertEquals(ActionOutcome.FAILED, mismatch.outcome());
        assertEquals(MachineActionExecutor.STATION_UNAVAILABLE, mismatch.code());
        assertEquals(0, wrongConfig.actuator.calls);

        Fixture blocked = new Fixture();
        blocked.inputs.put(ORE_KEY, 4);
        blocked.configuration = new LinkedHashMap<>(blocked.config);
        blocked.outputBlocked = true;
        blocked.blocker = "output_full";
        MachineActionResult full = blocked.executor().execute(MachineActionKind.START, blocked.request("start-full"));
        assertEquals(ActionOutcome.FAILED, full.outcome());
        assertEquals(MachineActionExecutor.OUTPUT_INCOMPLETE, full.code());
        assertEquals(0, blocked.actuator.calls);
        assertTrue(!blocked.running);
    }

    @Test
    void cancelledOrPausedRequestDoesNotStartAndWrongStationObservationFailsClosed() {
        Fixture cancelled = new Fixture();
        cancelled.cancellation.put("start-cancelled", true);
        MachineActionResult cancelledResult = cancelled.executor().execute(MachineActionKind.START,
                cancelled.request("start-cancelled"));
        assertEquals(ActionOutcome.FAILED, cancelledResult.outcome());
        assertEquals(MachineActionExecutor.NEEDS_ATTENTION, cancelledResult.code());
        assertEquals("cancelled", cancelledResult.evidence().values().get("guard"));
        assertEquals(0, cancelled.actuator.calls);

        Fixture paused = new Fixture();
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        MachineActionResult pauseResult = paused.executor().execute(MachineActionKind.CONFIGURE,
                paused.request("configure-paused"));
        assertEquals(ActionOutcome.FAILED, pauseResult.outcome());
        assertEquals(MachineActionExecutor.NEEDS_ATTENTION, pauseResult.code());
        assertEquals("control_not_auto", pauseResult.evidence().values().get("guard"));
        assertEquals(0, paused.actuator.calls);

        Fixture absent = new Fixture();
        absent.available = false;
        MachineActionResult noObs = absent.executor().execute(MachineActionKind.CONFIGURE,
                absent.request("configure-unknown"));
        assertEquals(ActionOutcome.FAILED, noObs.outcome());
        assertEquals(MachineActionExecutor.STATION_UNAVAILABLE, noObs.code());
        assertEquals(0, absent.actuator.calls);
    }

    @Test
    void collectOnlyCurrentBaselineDeltaAndRequiresFreshClearedReadback() throws Exception {
        Fixture f = new Fixture();
        String ingot = INGOT.canonical();
        String slag = SLAG.canonical();
        f.outputs.put(ingot, 14);
        f.outputs.put(slag, 9);
        f.baselines.put(ingot, 10);
        f.baselines.put(slag, 5);
        MachineActionResult result = f.executor().execute(MachineActionKind.COLLECT,
                f.request("collect-1"));
        assertEquals(ActionOutcome.CONFIRMED, result.outcome(), result.toString());
        assertEquals(2, f.actuator.calls);
        assertEquals(10, f.outputs.get(ingot), "old stock baseline stays untouched");
        assertEquals(5, f.outputs.get(slag));
        assertEquals(2, result.receipts().size());
        for (Receipt receipt : result.receipts()) {
            assertEquals(ReceiptKind.COLLECT, receipt.kind());
            assertEquals(ReceiptStatus.CONFIRMED, receipt.status());
            assertEquals(4, receipt.expected());
            assertEquals(4, receipt.observed());
        }
        assertFalse(result.toString().contains("loot"));
    }

    @Test
    void collectBlockedIncompletePartialUncertainAndAmbiguousOwnershipNeverClaimSuccess() {
        Fixture blocked = new Fixture();
        blocked.baselines.put(INGOT_KEY, 0);
        blocked.outputs.put(INGOT_KEY, 4);
        blocked.outputBlocked = true;
        blocked.blocker = "inventory_full";
        MachineActionResult block = blocked.executor().execute(MachineActionKind.COLLECT, blocked.request("collect-blocked"));
        assertEquals(ActionOutcome.BLOCKED, block.outcome());
        assertEquals(MachineActionExecutor.OUTPUT_INCOMPLETE, block.code());
        assertEquals(0, blocked.actuator.calls);
        assertEquals(4, blocked.outputs.get(INGOT_KEY), "blocked inventory never drops items");

        Fixture incomplete = new Fixture();
        incomplete.executor().execute(MachineActionKind.COLLECT, incomplete.request("collect-incomplete"));
        MachineActionResult missing = incomplete.executor().execute(MachineActionKind.COLLECT,
                incomplete.request("collect-incomplete-2"));
        assertEquals(ActionOutcome.BLOCKED, missing.outcome());
        assertEquals(MachineActionExecutor.OUTPUT_INCOMPLETE, missing.code());
        assertEquals(0, incomplete.actuator.calls);

        Fixture partial = new Fixture();
        partial.outputs.put(INGOT_KEY, 2);
        partial.outputs.put(SLAG_KEY, 4);
        partial.baselines.put(INGOT_KEY, 0);
        partial.baselines.put(SLAG_KEY, 0);
        partial.actuator.override = c -> {
            if (c.key().equals(INGOT_KEY)) {
                partial.outputs.put(INGOT_KEY, 1);
                return MachineActionPorts.Actuation.applied(Map.of(INGOT_KEY, 1),
                        ActionEvidence.of("short_move", "true"));
            }
            return null;
        };
        MachineActionResult half = partial.executor().execute(MachineActionKind.COLLECT,
                partial.request("collect-half"));
        assertEquals(ActionOutcome.PARTIAL, half.outcome(), half.toString());
        assertEquals(MachineActionExecutor.RECEIPT_PARTIAL, half.code());
        assertEquals(1, half.receipts().size());
        assertEquals(ReceiptStatus.PARTIAL, half.receipts().get(0).status());
        assertEquals(1, half.receipts().get(0).observed());
        assertEquals(1, partial.actuator.calls, "partial withdraw stops, does not replay same action");

        Fixture ambiguous = new Fixture();
        ambiguous.outputs.put(INGOT_KEY, 4);
        ambiguous.outputOwner = new OutputOwner("other-order", 0, CLAIM_COLLECT);
        MachineActionResult other = ambiguous.executor().execute(MachineActionKind.COLLECT,
                ambiguous.request("collect-other"));
        assertEquals(ActionOutcome.FAILED, other.outcome());
        assertEquals(MachineActionExecutor.OWNERSHIP_AMBIGUOUS, other.code());
        assertEquals(0, ambiguous.actuator.calls);
        assertEquals(4, ambiguous.outputs.get(INGOT_KEY));
    }
}
