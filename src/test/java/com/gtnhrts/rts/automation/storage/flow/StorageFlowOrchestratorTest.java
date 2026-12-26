package com.gtnhrts.rts.automation.storage.flow;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.ReceiptState;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.storage.TransferPlan;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import com.gtnhrts.rts.api.storage.TransferResult;
import com.gtnhrts.rts.api.storage.TransferStatus;
import com.gtnhrts.rts.api.storage.TransferStep;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowDecision;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowObservation;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.FlowTerminal;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanRequest;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanResult;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanIssue;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** P043 r2 orchestrator tests over fake Storage/Ledger/Runner/Control; no game client is started. */
final class StorageFlowOrchestratorTest {
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final StorageId PLAYER = new StorageId("v1/test/player/test");
    static final StorageId CHEST = new StorageId("v1/test/CHEST/0/1/64/2");
    static final StorageRef PLAYER_REF = new StorageRef(PLAYER, "vanilla.player");
    static final StorageRef CHEST_REF = new StorageRef(CHEST, "vanilla.chest");
    static final TaskId TASK = TaskId.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));
    static final InstructionId INSTRUCTION = InstructionId.of(UUID.fromString("00000000-0000-0000-0000-000000000002"));

    static StorageEntry entry(StorageId id, int slot, ResourceKey key, long amount, int cap) {
        return new StorageEntry(new SlotRef(id, slot), key, amount, key.unit(), cap, Confidence.CONFIRMED, 10L);
    }

    static StorageSnapshot snapshot(StorageId id, Source source, long amount) {
        List<StorageEntry> entries = amount <= 0 ? List.of() : List.of(entry(id, 0, IRON, amount, 64));
        return new StorageSnapshot(id, 10L, 1L, source, Confidence.CONFIRMED, entries, List.of());
    }

    static FlowRequest fetch(int amount, boolean allowPartial) {
        FlowConstraints c = new FlowConstraints(allowPartial, false, false, true, false, 8, 10);
        return new FlowRequest("flow-fetch-case", FlowKind.FETCH, List.of(ResourceAmount.items(IRON, amount)), List.of(),
                List.of(CHEST), null, List.of(), List.of(), c);
    }

    static FlowRequest deposit(int amount, boolean allowPartial) {
        FlowConstraints c = new FlowConstraints(allowPartial, false, false, true, false, 8, 10);
        return new FlowRequest("flow-deposit-case", FlowKind.DEPOSIT, List.of(ResourceAmount.items(IRON, amount)),
                List.of(), List.of(), CHEST, List.of(), List.of(), c);
    }

    static StorageFlowOrchestrator.PlanSource oneStepPlans() {
        return req -> {
            ResourceKey key = req.demands().get(0).key();
            long amount = req.demands().get(0).amount();
            TransferStep step = new TransferStep(0, new SlotRef(req.from().id(), 0), new SlotRef(req.to().id(), 0),
                    key, amount, key.unit(), false);
            TransferPlan plan = new TransferPlan(req.planId(), req.from(), req.to(), req.policy(), List.of(step),
                    req.createdAtTick());
            return new TransferPlanResult(plan, true, List.of(), Map.of(key, amount), Map.of(),
                    req.createdAtTick());
        };
    }

    static Env env(long playerIron, long chestIron) {
        Env env = new Env();
        env.storage.put(PLAYER, snapshot(PLAYER, Source.PLAYER_INVENTORY, playerIron));
        env.storage.put(CHEST, snapshot(CHEST, Source.CONTAINER, chestIron));
        return env;
    }

    static final class Env {
        final FakeStorage storage = new FakeStorage(PLAYER_REF, CHEST_REF);
        final FakeLedger ledger = new FakeLedger();
        final FakeRunner runner = new FakeRunner();
        final FakeControl control = new FakeControl();
        final FakeTicker ticker = new FakeTicker(10L);
        final FakeServices services = new FakeServices();

        StorageFlowOrchestrator orchestrator(StorageFlowOrchestrator.PlanSource source) {
            return new StorageFlowOrchestrator(services, storage, ledger, control, ticker, runner,
                    new com.gtnhrts.rts.autocore.storage.flow.StorageFlowPlanner(), source);
        }
    }

    @Test
    void fetchReservesPlansLoadsFromReceiptAndReleasesUnusedWithoutReplay() {
        Env env = env(0, 20);
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        FlowRequest request = fetch(8, false);
        FlowDecision begun = flow.begin(request, TASK, INSTRUCTION);
        assertEquals(FlowDecision.Kind.MOVE, begun.kind());
        assertEquals(1, env.runner.started.size());
        String firstPlanId = env.runner.started.get(0).planId();
        assertTrue(firstPlanId.startsWith("flow-fetch-case:"));
        assertEquals(1, env.ledger.reservations.size());
        Reservation reserved = env.ledger.reservations.values().iterator().next();
        assertEquals(8, reserved.reservedAmount());
        assertEquals(ReservationState.RESERVED, reserved.state());

        FlowDecision done = flow.tick(11L);
        assertEquals(FlowDecision.Kind.DONE, done.kind());
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals("", done.errorCode());
        assertEquals(1, env.runner.advances);
        Reservation loaded = env.ledger.reservations.get(reserved.id());
        assertEquals(8, loaded.loadedAmount(), "FETCH loads against the arrival receipt");
        assertEquals(0, loaded.confirmedAmount(), "FETCH never confirms another task's receipt path");
        assertEquals(ReservationState.LOADED, loaded.state());
        assertEquals(8, flow.state().confirmed().get(IRON.canonical()));
        assertEquals(1, flow.state().appliedReceiptIds().size());
        assertEquals("8", done.evidence().get(StorageFlowOrchestrator.evidenceKey("confirmed", IRON)));
        assertEquals("0", done.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        FlowDecision repeated = flow.tick(12L);
        assertEquals(done, repeated);
        assertEquals(1, env.runner.advances, "terminal tick is idempotent and never re-advances");
        assertEquals(1, env.runner.started.size(), "completed flow does not start a replay batch");
    }

    @Test
    void partialReceiptAdvancesBatchAndLaterFailurePreservesResidualAsPartial() {
        Env env = env(0, 20);
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.PARTIAL, "", plan -> List.of(
                receipt("r-part", 0, IRON, 8, 5, 0, ReceiptState.PARTIAL, 11L))));
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.FAILED, "RTS-RES-016", plan -> List.of()));
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        flow.begin(fetch(8, true), TASK, INSTRUCTION);
        FlowDecision afterPartial = flow.tick(11L);
        assertEquals(FlowDecision.Kind.MOVE, afterPartial.kind(), "partial receipt leaves a second whole batch to plan");
        assertEquals(2, env.runner.started.size());
        assertEquals("5", flow.state().confirmed().get(IRON.canonical()).toString());
        Reservation first = env.ledger.reservations.values().iterator().next();
        assertEquals(5, first.loadedAmount());
        assertEquals(3, first.releasedAmount(), "reserved but unloaded remainder is released");

        FlowDecision terminal = flow.tick(12L);
        assertEquals(FlowDecision.Kind.DONE, terminal.kind());
        assertEquals(FlowTerminal.PARTIAL, terminal.terminal());
        assertEquals("RTS-RES-016", terminal.errorCode());
        assertEquals("3", terminal.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        assertEquals("5", terminal.evidence().get(StorageFlowOrchestrator.evidenceKey("confirmed", IRON)));
        assertEquals(5, flow.state().confirmed().get(IRON.canonical()));
        assertEquals(3, flow.state().residual().get(IRON.canonical()));
        assertTrue(flow.state().appliedReceiptIds().contains("r-part"));
        int advances = env.runner.advances;
        assertEquals(FlowTerminal.PARTIAL, flow.tick(13L).terminal());
        assertEquals(advances, env.runner.advances, "no failed receipt/batch is replayed");
    }

    @Test
    void depositPartialCapacityThenFailureKeepsUnmovedResidualAndNoInFlight() {
        Env env = env(20, 0);
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.PARTIAL, "", plan -> List.of(
                receipt("d-part", 0, IRON, 12, 7, 0, ReceiptState.PARTIAL, 11L))));
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.FAILED, "RTS-RES-016", plan -> List.of()));
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        flow.begin(deposit(12, true), TASK, INSTRUCTION);
        FlowDecision second = flow.tick(11L);
        assertEquals(FlowDecision.Kind.MOVE, second.kind());
        assertEquals(2, env.runner.started.size());
        FlowDecision terminal = flow.tick(12L);
        assertEquals(FlowTerminal.PARTIAL, terminal.terminal());
        assertEquals("RTS-RES-016", terminal.errorCode());
        assertEquals("5", terminal.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        assertEquals(7, flow.state().confirmed().get(IRON.canonical()));
        assertEquals(5, flow.state().residual().get(IRON.canonical()));
        assertTrue(flow.state().anyWorldChange());
        assertTrue(env.ledger.inFlight.isEmpty(), "temporary in-flight is cleared after each batch");
        assertTrue(env.ledger.events.stream().anyMatch(e -> e.startsWith("note:")));
        int advances = env.runner.advances;
        flow.tick(13L);
        assertEquals(advances, env.runner.advances);
    }

    @Test
    void strictCapacityRefusalLeavesNoRunReservationOrInFlight() {
        Env env = env(20, 0);
        StorageFlowOrchestrator.PlanSource refused = req -> new TransferPlanResult(null, false,
                List.of(new TransferPlanIssue("RTS-RES-016", "rts.automation.transferplan.issue.016", IRON, "capacity")),
                Map.of(), Map.of(IRON, 12L), req.createdAtTick());
        StorageFlowOrchestrator flow = env.orchestrator(refused);
        FlowDecision decision = flow.begin(deposit(12, false), TASK, INSTRUCTION);
        assertEquals(FlowTerminal.FAILED, decision.terminal());
        assertEquals("RTS-RES-016", decision.errorCode());
        assertEquals("12", decision.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        assertTrue(env.runner.started.isEmpty(), "refused P032 plan is never handed to P042");
        assertTrue(env.ledger.reservations.isEmpty());
        assertTrue(env.ledger.events.isEmpty(), "strict refusal performs zero ledger writes including noteInFlight");
    }

    @Test
    void unknownReceiptStopsExecutionAsUncertainAndNeverAppliesSameReceiptTwice() {
        Env env = env(0, 20);
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.UNCERTAIN, "RTS-RES-017", plan -> List.of(
                receipt("r-unknown", 0, IRON, 8, 0, 0, ReceiptState.UNCONFIRMED, 11L))));
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        flow.begin(fetch(8, false), TASK, INSTRUCTION);
        FlowDecision terminal = flow.tick(11L);
        assertEquals(FlowTerminal.UNCERTAIN, terminal.terminal());
        assertEquals("RTS-RES-017", terminal.errorCode());
        assertTrue(flow.state().unknown());
        assertEquals(List.of("r-unknown"), flow.state().appliedReceiptIds());
        assertEquals(0L, flow.state().confirmed().getOrDefault(IRON.canonical(), 0L),
                "UNCONFIRMED receipt contributes no confirmed world change");
        assertFalse(flow.state().anyWorldChange());
        Reservation reservation = env.ledger.reservations.values().iterator().next();
        assertEquals(0, reservation.loadedAmount());
        assertEquals(0, reservation.confirmedAmount());
        int advances = env.runner.advances;
        assertEquals(terminal, flow.tick(12L));
        assertEquals(advances, env.runner.advances);
        assertEquals(1, flow.state().appliedReceiptIds().size(), "applied receipt id is not replayed");
    }

    @Test
    void cancellationBeforeChangeIsCancelledAndAfterConfirmedReceiptIsPartial() {
        Env before = env(0, 20);
        before.runner.enqueue(new FakeRunner.Script(TransferStatus.COMPLETED, "", plan -> List.of(
                receipt("never-applied", 0, IRON, 8, 8, 0, ReceiptState.CONFIRMED, 11L))));
        StorageFlowOrchestrator first = before.orchestrator(oneStepPlans());
        first.begin(fetch(8, false), TASK, INSTRUCTION);
        FlowDecision cancelled = first.cancel("RTS-INT-017", 11L);
        assertEquals(FlowTerminal.CANCELLED, cancelled.terminal());
        assertEquals(1, before.runner.cancels);
        assertFalse(first.state().anyWorldChange());
        assertTrue(first.state().appliedReceiptIds().isEmpty(), "cancelled run's fabricated future receipt is not applied");
        Reservation released = before.ledger.reservations.values().iterator().next();
        assertEquals(8, released.releasedAmount(), "unused FETCH reservation is released");
        assertEquals(0, released.loadedAmount());
        assertEquals(cancelled, first.tick(12L));
        assertEquals(1, before.runner.cancels);

        Env after = env(20, 0);
        after.runner.enqueue(new FakeRunner.Script(TransferStatus.PARTIAL, "", plan -> List.of(
                receipt("first", 0, IRON, 12, 5, 0, ReceiptState.PARTIAL, 11L))));
        after.runner.enqueue(new FakeRunner.Script(TransferStatus.COMPLETED, "", plan -> List.of(
                receipt("second", 0, IRON, 7, 7, 0, ReceiptState.CONFIRMED, 12L))));
        StorageFlowOrchestrator second = after.orchestrator(oneStepPlans());
        second.begin(deposit(12, true), TASK, INSTRUCTION);
        FlowDecision next = second.tick(11L);
        assertEquals(FlowDecision.Kind.MOVE, next.kind());
        FlowDecision partial = second.cancel("RTS-INT-017", 12L);
        assertEquals(FlowTerminal.PARTIAL, partial.terminal());
        assertEquals("5", partial.evidence().get(StorageFlowOrchestrator.evidenceKey("confirmed", IRON)));
        assertEquals("7", partial.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        assertEquals(1, after.runner.cancels, "only the active second run is cancelled");
        assertFalse(second.state().appliedReceiptIds().contains("second"),
                "cancel returned no new receipt; never applies pre-scripted success");
    }

    @Test
    void freshReadOnlyReconcileClassifiesCompletedPartialCancelledOrUncertainWithoutWrites() {
        Env env = env(0, 20);
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        FlowRequest request = fetch(8, false);
        flow.begin(request, TASK, INSTRUCTION);
        int ledgerBefore = env.ledger.events.size();
        int startsBefore = env.runner.started.size();

        env.storage.put(PLAYER, snapshot(PLAYER, Source.PLAYER_INVENTORY, 8));
        env.storage.put(CHEST, snapshot(CHEST, Source.CONTAINER, 12));
        FlowObservation completedObs = flow.observeFresh(20L);
        FlowDecision completed = flow.reconcile(request, completedObs);
        assertEquals(FlowTerminal.COMPLETED, completed.terminal());
        assertEquals("8", completed.evidence().get(StorageFlowOrchestrator.evidenceKey("observed", IRON)));

        env.storage.put(PLAYER, snapshot(PLAYER, Source.PLAYER_INVENTORY, 3));
        env.storage.put(CHEST, snapshot(CHEST, Source.CONTAINER, 17));
        FlowDecision partial = flow.reconcile(request, flow.observeFresh(21L));
        assertEquals(FlowTerminal.PARTIAL, partial.terminal());
        assertEquals("RTS-RES-012", partial.errorCode());

        env.storage.put(PLAYER, snapshot(PLAYER, Source.PLAYER_INVENTORY, 0));
        env.storage.put(CHEST, snapshot(CHEST, Source.CONTAINER, 20));
        FlowDecision cancelled = flow.reconcile(request, flow.observeFresh(22L));
        assertEquals(FlowTerminal.CANCELLED, cancelled.terminal());

        env.storage.put(PLAYER, snapshot(PLAYER, Source.PLAYER_INVENTORY, 9));
        env.storage.put(CHEST, snapshot(CHEST, Source.CONTAINER, 11));
        FlowDecision uncertain = flow.reconcile(request, flow.observeFresh(23L));
        assertEquals(FlowTerminal.UNCERTAIN, uncertain.terminal());
        assertEquals("RTS-RES-017", uncertain.errorCode());

        assertEquals(ledgerBefore, env.ledger.events.size(), "reconcile never writes reservations/ledger/in-flight");
        assertEquals(startsBefore, env.runner.started.size(), "reconcile never starts/replays a transfer");
        assertEquals(0, env.runner.advances, "reconcile never runs P042");
        assertEquals(flow.tick(24L), flow.tick(24L));
    }

    @Test
    void defaultP032PlanSourceComputesSimpleFetchPlanThroughFakeExecutor() {
        Env env = env(0, 20);
        StorageFlowOrchestrator flow = new StorageFlowOrchestrator(env.services, env.storage, env.ledger,
                env.control, env.ticker, env.runner);
        FlowDecision begun = flow.begin(fetch(8, false), TASK, INSTRUCTION);
        assertEquals(FlowDecision.Kind.MOVE, begun.kind(), "default production source calls actual P032 TransferPlanner");
        assertEquals(1, env.runner.started.size());
        TransferPlan plan = env.runner.started.get(0);
        assertFalse(plan.steps().isEmpty());
        assertEquals(IRON, plan.steps().get(0).key());
        assertEquals(8, plan.steps().stream().mapToLong(TransferStep::amount).sum());
        FlowDecision done = flow.tick(11L);
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals(8, flow.state().confirmed().get(IRON.canonical()));
    }

    @Test
    void returnFullRecordedStorageUsesOnlyExplicitFallbackTargetAndReportsReturnedEvidence() {
        Env env = env(4, 0);
        StorageId fallback = new StorageId("v1/test/CHEST/fallback");
        env.storage.put(fallback, snapshot(fallback, Source.CONTAINER, 0));
        StorageFlowOrchestrator.PlanSource capacityAware = req -> {
            if (req.to().id().equals(CHEST)) {
                return new TransferPlanResult(null, false, List.of(new TransferPlanIssue("RTS-RES-016", "rts.automation.transferplan.issue.016", IRON, "capacity")),
                        Map.of(), Map.of(IRON, 4L), req.createdAtTick());
            }
            return oneStepPlans().plan(req);
        };
        StorageFlowOrchestrator flow = env.orchestrator(capacityAware);
        com.gtnhrts.rts.autocore.storage.flow.StashRecord recorded =
                new com.gtnhrts.rts.autocore.storage.flow.StashRecord("s1", CHEST, IRON, 4, 0, 10L);
        FlowRequest request = new FlowRequest("return-fallback", FlowKind.RETURN,
                List.of(ResourceAmount.items(IRON, 4)), List.of(), List.of(), fallback, List.of(recorded), List.of(),
                FlowConstraints.defaults(FlowKind.RETURN));
        FlowDecision begun = flow.begin(request, TASK, INSTRUCTION);
        assertEquals(FlowDecision.Kind.MOVE, begun.kind());
        assertEquals(fallback, begun.to(), "full recorded storage falls back only to the explicit target");
        assertEquals(1, env.runner.started.size());
        assertEquals(fallback, env.runner.started.get(0).to().id());
        FlowDecision done = flow.tick(11L);
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals("4", done.evidence().get("stash.s1.returned"));
        assertEquals(4, flow.state().confirmed().get(IRON.canonical()));
    }

    @Test
    void explicitDepositReservationIsConfirmedFromReceiptWhileStashStaysLoadedAndRecordsItsEvidence() {
        Env env = env(20, 0);
        Reservation depositReservation = env.ledger.seed(TASK, ReservationKind.STOCK, IRON, 10, 10, 0, 0, 0,
                ReservationState.LOADED, new SlotRef(PLAYER, 0), 0L);
        FlowRequest depositRequest = new FlowRequest("dep-confirm", FlowKind.DEPOSIT,
                List.of(ResourceAmount.items(IRON, 8)), List.of(), List.of(), CHEST, List.of(),
                List.of(depositReservation.id()), FlowConstraints.defaults(FlowKind.DEPOSIT));
        StorageFlowOrchestrator depositFlow = env.orchestrator(oneStepPlans());
        assertEquals(FlowDecision.Kind.MOVE, depositFlow.begin(depositRequest, TASK, INSTRUCTION).kind());
        FlowDecision done = depositFlow.tick(11L);
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        Reservation confirmed = env.ledger.reservations.get(depositReservation.id());
        assertEquals(8, confirmed.confirmedAmount(), "only the receipt-confirmed amount is confirmed");
        assertEquals(10, confirmed.loadedAmount(), "existing loaded reservation is not rewritten as a second reservation");
        assertEquals(ReservationState.LOADED, confirmed.state());
        assertEquals(1, env.ledger.events.stream().filter(e -> e.startsWith("confirm:")).count());
        assertTrue(env.ledger.inFlight.isEmpty());
        assertTrue(env.ledger.events.contains("clear"));

        Env stashEnv = env(20, 0);
        Reservation loadedReservation = stashEnv.ledger.seed(TASK, ReservationKind.STOCK, IRON, 5, 5, 0, 0, 0,
                ReservationState.LOADED, new SlotRef(PLAYER, 0), 0L);
        FlowRequest stashRequest = new FlowRequest("stash-evidence", FlowKind.STASH,
                List.of(ResourceAmount.items(IRON, 5)), List.of(), List.of(), CHEST, List.of(),
                List.of(loadedReservation.id()), FlowConstraints.defaults(FlowKind.STASH));
        StorageFlowOrchestrator stashFlow = stashEnv.orchestrator(oneStepPlans());
        assertEquals(FlowDecision.Kind.MOVE, stashFlow.begin(stashRequest, TASK, INSTRUCTION).kind());
        FlowDecision stashed = stashFlow.tick(11L);
        assertEquals(FlowTerminal.COMPLETED, stashed.terminal());
        Reservation afterStash = stashEnv.ledger.reservations.get(loadedReservation.id());
        assertEquals(5, afterStash.loadedAmount());
        assertEquals(0, afterStash.confirmedAmount(), "STASH keeps the reservation LOADED and never confirms it");
        assertEquals(ReservationState.LOADED, afterStash.state());
        assertEquals(0, stashEnv.ledger.events.stream().filter(e -> e.startsWith("confirm:")).count());
        assertEquals(1, stashFlow.state().stashes().size());
        var stash = stashFlow.state().stashes().get(0);
        assertEquals(CHEST, stash.storage());
        assertEquals(IRON, stash.key());
        assertEquals(5, stash.amount());
        assertEquals(-1, stash.slotIndex());
        assertEquals(10, stash.recordedAtTick());
        assertFalse(stash.stashId().isBlank());
        assertTrue(stashEnv.ledger.inFlight.isEmpty(), "temporary in-flight is cleared after the stash batch");
    }

    @Test
    void controlTakeoverBeforeAdvanceCancelsWithoutConfirmedWorldChangeOrRunnerAdvance() {
        Env env = env(0, 20);
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        flow.begin(fetch(8, false), TASK, INSTRUCTION);
        env.control.canAuto = false;
        FlowDecision cancelled = flow.tick(11L);
        assertEquals(FlowTerminal.CANCELLED, cancelled.terminal());
        assertEquals("RTS-INT-017", cancelled.errorCode());
        assertEquals(0, env.runner.advances, "control loss prevents advancing P042");
        assertEquals(1, env.runner.cancels);
        assertFalse(flow.state().anyWorldChange());
        assertEquals(8, env.ledger.reservations.values().iterator().next().releasedAmount());
    }

    @Test
    void reservationDenialFailsWithLedgerCodeAndNeverStartsRunnerOrPartiallyReserves() {
        Env env = env(0, 20);
        env.ledger.denyNextReserve = "RTS-RES-002";
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        FlowDecision failed = flow.begin(fetch(8, false), TASK, INSTRUCTION);
        assertEquals(FlowDecision.Kind.DONE, failed.kind());
        assertEquals(FlowTerminal.FAILED, failed.terminal());
        assertEquals("RTS-RES-002", failed.errorCode());
        assertEquals("8", failed.evidence().get(StorageFlowOrchestrator.evidenceKey("residual", IRON)));
        assertTrue(env.runner.started.isEmpty(), "denied reservation never hands a plan to P042");
        assertTrue(env.ledger.reservations.isEmpty());
        assertEquals(List.of("reserve:8"), env.ledger.events);
        assertFalse(env.ledger.inFlight.containsKey(IRON.canonical()));
    }

    @Test
    void returnConfirmsLoadedReservationOnceWhenSameReceiptIsReturnedTwice() {
        Env env = env(4, 0);
        Reservation seeded = env.ledger.seed(TASK, ReservationKind.STOCK, IRON, 4, 4, 0, 0, 0,
                ReservationState.LOADED, new SlotRef(PLAYER, 0), 0L);
        com.gtnhrts.rts.autocore.storage.flow.StashRecord recorded =
                new com.gtnhrts.rts.autocore.storage.flow.StashRecord("s1", CHEST, IRON, 4, 0, 10L);
        FlowRequest request = new FlowRequest("return-confirm", FlowKind.RETURN,
                List.of(ResourceAmount.items(IRON, 4)), List.of(), List.of(), null, List.of(recorded),
                List.of(seeded.id()), FlowConstraints.defaults(FlowKind.RETURN));
        TransferReceipt once = receipt("ret-1", 0, IRON, 4, 4, 0, ReceiptState.CONFIRMED, 11L);
        env.runner.enqueue(new FakeRunner.Script(TransferStatus.COMPLETED, "", plan -> List.of(once, once)));
        StorageFlowOrchestrator flow = env.orchestrator(oneStepPlans());
        assertEquals(FlowDecision.Kind.MOVE, flow.begin(request, TASK, INSTRUCTION).kind());
        FlowDecision done = flow.tick(11L);
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        Reservation after = env.ledger.reservations.get(seeded.id());
        assertEquals(4, after.confirmedAmount(), "duplicate receipt must not confirm twice");
        assertEquals(ReservationState.CONFIRMED, after.state());
        assertEquals(1, env.ledger.events.stream().filter(e -> e.startsWith("confirm:")).count());
        assertEquals(List.of("ret-1"), flow.state().appliedReceiptIds());
        assertEquals("4", done.evidence().get("stash.s1.returned"));
        assertEquals("applied", done.evidence().get("receipt.ret-1"));
        assertNotNull(done.evidence().get("reserve." + seeded.id().canonical()));
    }

    static TransferReceipt receipt(String id, int step, ResourceKey key, long requested, long confirmed, long lost,
            ReceiptState state, long tick) {
        return new TransferReceipt(id, step, key, requested, confirmed, lost, state, Map.of("fake", "yes"), tick);
    }
}

final class FakeServices implements RtsServices {
    @Override
    public <T> Optional<T> find(Class<T> type) {
        return Optional.empty();
    }

    @Override
    public <T> T require(Class<T> type) {
        throw new IllegalStateException("missing " + type);
    }

    @Override
    public boolean has(Class<?> type) {
        return false;
    }
}

final class FakeTicker implements Ticker {
    long tick;

    FakeTicker(long tick) {
        this.tick = tick;
    }

    @Override
    public long tick() {
        return tick;
    }
}

final class FakeControl implements PlayerControl {
    boolean canAuto = true;
    int pauseRequests;

    @Override
    public ControlOwner owner() {
        return canAuto ? ControlOwner.AUTO : ControlOwner.PLAYER;
    }

    @Override
    public PlayerControl.Reason reason() {
        return PlayerControl.Reason.NONE;
    }

    @Override
    public long sinceTick() {
        return 0L;
    }

    @Override
    public boolean canAutoRun() {
        return canAuto;
    }

    @Override
    public PlayerControlState state() {
        return new PlayerControlState(owner(), PlayerControl.Reason.NONE, 0L, 0L, null);
    }

    @Override
    public void requestPlayerOwnership(PlayerControl.Reason reason, long tick) {
    }

    @Override
    public void requestPause(PlayerControl.Reason reason, long tick) {
        pauseRequests++;
    }

    @Override
    public void requestResume(long tick) {
    }

    @Override
    public void requestEmergencyStop(long tick) {
    }

    @Override
    public void requestAutoAfterPlayer(long tick) {
    }

    @Override
    public ControlLease acquireAuto(TaskId taskId, long tick) {
        return null;
    }

    @Override
    public boolean releaseAuto(ControlLease lease, long tick) {
        return false;
    }
}

final class FakeStorage implements StorageService {
    private final LinkedHashMap<StorageId, StorageSnapshot> snapshots = new LinkedHashMap<>();
    private final LinkedHashMap<StorageId, StorageRef> refs = new LinkedHashMap<>();

    FakeStorage(StorageRef... initial) {
        for (StorageRef ref : initial) refs.put(ref.id(), ref);
    }

    void put(StorageId id, StorageSnapshot snapshot) {
        snapshots.put(id, snapshot);
        refs.putIfAbsent(id, new StorageRef(id, "test.provider"));
    }

    @Override
    public StorageSnapshot snapshot(StorageRef ref) {
        return snapshots.get(ref.id());
    }

    @Override
    public Optional<StorageSnapshot> cached(StorageId id) {
        return Optional.empty();
    }

    @Override
    public StorageProvider providerFor(StorageId id) {
        return null;
    }

    @Override
    public List<StorageRef> knownStorages() {
        return List.copyOf(refs.values());
    }
}

final class FakeLedger implements ReservationLedger {
    final LinkedHashMap<ReservationId, Reservation> reservations = new LinkedHashMap<>();
    final List<String> events = new ArrayList<>();
    final LinkedHashMap<String, Long> inFlight = new LinkedHashMap<>();
    long nextId = 1L;
    String denyNextReserve;

    @Override
    public Reservation reserve(ReservationRequest request, long tick) {
        events.add("reserve:" + request.amount().amount());
        if (denyNextReserve != null) {
            String code = denyNextReserve;
            denyNextReserve = null;
            throw new ReservationDeniedException(code);
        }
        ReservationId id = new ReservationId(new UUID(0L, nextId++));
        long expires = request.ttlTicks() == 0 ? 0L : tick + request.ttlTicks();
        Reservation reservation = new Reservation(id, request.taskId(), request.kind(), request.amount().key(),
                request.amount().amount(), 0L, 0L, 0L, 0L, ReservationState.RESERVED, request.sourceSlot(), tick,
                expires);
        reservations.put(id, reservation);
        return reservation;
    }

    Reservation update(Reservation old, long loaded, long confirmed, long released, long lost,
            ReservationState state, long tick) {
        Reservation next = new Reservation(old.id(), old.taskId(), old.kind(), old.key(), old.reservedAmount(),
                loaded, confirmed, released, lost, state, old.sourceSlot(), tick, old.expiresAtTick());
        reservations.put(old.id(), next);
        return next;
    }

    @Override
    public Reservation markLoaded(ReservationId id, long amount, long tick) {
        events.add("loaded:" + id + ":" + amount);
        Reservation old = require(id);
        if (amount <= 0 || amount > old.remaining() - old.loadedAmount()) {
            throw new ReservationDeniedException("RTS-RES-017");
        }
        return update(old, old.loadedAmount() + amount, old.confirmedAmount(), old.releasedAmount(), old.lostAmount(),
                ReservationState.LOADED, tick);
    }

    @Override
    public Reservation confirm(ReservationId id, long amount, long tick) {
        events.add("confirm:" + id + ":" + amount);
        Reservation old = require(id);
        if (amount <= 0 || amount > old.remaining()) throw new ReservationDeniedException("RTS-RES-015");
        long confirmed = old.confirmedAmount() + amount;
        ReservationState state = confirmed + old.releasedAmount() + old.lostAmount() == old.reservedAmount()
                ? ReservationState.CONFIRMED : old.state();
        return update(old, old.loadedAmount(), confirmed, old.releasedAmount(), old.lostAmount(), state, tick);
    }

    @Override
    public Reservation release(ReservationId id, long amount, String reasonKey, long tick) {
        events.add("release:" + id + ":" + amount);
        Reservation old = require(id);
        if (amount <= 0 || amount > old.remaining() - old.loadedAmount()) {
            throw new ReservationDeniedException("RTS-RES-015");
        }
        long released = old.releasedAmount() + amount;
        ReservationState state = old.confirmedAmount() + released + old.lostAmount() == old.reservedAmount()
                ? ReservationState.RELEASED : old.state();
        return update(old, old.loadedAmount(), old.confirmedAmount(), released, old.lostAmount(), state, tick);
    }

    @Override
    public Reservation markLost(ReservationId id, long amount, String reasonKey, long tick) {
        events.add("lost:" + id + ":" + amount);
        Reservation old = require(id);
        if (amount <= 0 || amount > old.remaining()) throw new ReservationDeniedException("RTS-RES-015");
        long lost = old.lostAmount() + amount;
        ReservationState state = old.confirmedAmount() + old.releasedAmount() + lost == old.reservedAmount()
                ? ReservationState.LOST : old.state();
        return update(old, old.loadedAmount(), old.confirmedAmount(), old.releasedAmount(), lost, state, tick);
    }

    private Reservation require(ReservationId id) {
        Reservation found = reservations.get(id);
        if (found == null) throw new ReservationDeniedException("RTS-RES-014");
        return found;
    }

    Reservation seed(TaskId task, ReservationKind kind, ResourceKey key, long reserved, long loaded, long confirmed,
            long released, long lost, ReservationState state, SlotRef slot, long tick) {
        ReservationId id = new ReservationId(new UUID(0L, nextId++));
        Reservation reservation = new Reservation(id, task, kind, key, reserved, loaded, confirmed, released, lost,
                state, slot, tick, 0L);
        reservations.put(id, reservation);
        return reservation;
    }

    @Override
    public long available(ResourceKey key, MatchMode match, long tick) {
        return 1_000_000L;
    }

    @Override
    public Optional<Reservation> findReservation(ReservationId id) {
        return Optional.ofNullable(reservations.get(id));
    }

    @Override
    public List<Reservation> reservations(TaskId taskId) {
        return reservations.values().stream().filter(r -> r.taskId().equals(taskId)).toList();
    }

    @Override
    public void noteInFlight(InstructionId instructionId, ResourceKey key, long amount, long tick) {
        events.add("note:" + key.canonical() + ":" + amount);
        inFlight.merge(key.canonical(), amount, Long::sum);
    }

    @Override
    public void clearInFlight(InstructionId instructionId, long tick) {
        events.add("clear");
        inFlight.clear();
    }

    @Override
    public SupplyClaim createClaim(TaskId parentTaskId, TaskId childTaskId, ResourceKey key, long amount, long tick) {
        throw new UnsupportedOperationException("not needed for P043 flow tests");
    }

    @Override
    public SupplyClaim deliverClaim(ReservationId claimId, long amount, StorageId storageId, long tick) {
        throw new UnsupportedOperationException("not needed for P043 flow tests");
    }

    @Override
    public SupplyClaim consumeClaim(ReservationId claimId, long amount, long tick) {
        throw new UnsupportedOperationException("not needed for P043 flow tests");
    }

    @Override
    public SupplyClaim releaseClaim(ReservationId claimId, long amount, String reasonKey, long tick) {
        throw new UnsupportedOperationException("not needed for P043 flow tests");
    }

    @Override
    public SupplyClaim loseClaim(ReservationId claimId, long amount, String reasonKey, long tick) {
        throw new UnsupportedOperationException("not needed for P043 flow tests");
    }

    @Override
    public Optional<SupplyClaim> findClaim(ReservationId claimId) {
        return Optional.empty();
    }

    @Override
    public List<SupplyClaim> claimsOfParent(TaskId parentTaskId) {
        return List.of();
    }

    @Override
    public void observe(StorageSnapshot snapshot) {
    }

    @Override
    public void rebuild(long tick) {
    }
}

final class FakeRunner implements TransferStepRunner {
    static final class Script {
        final TransferStatus status;
        final String errorCode;
        final Function<TransferPlan, List<TransferReceipt>> receipts;

        Script(TransferStatus status, String errorCode, Function<TransferPlan, List<TransferReceipt>> receipts) {
            this.status = status;
            this.errorCode = errorCode;
            this.receipts = receipts;
        }
    }

    static final class Run {
        final TransferPlan plan;
        final List<TransferReceipt> receipts;
        final List<TransferReceipt> pending;
        final TransferResult result;

        Run(TransferPlan plan, List<TransferReceipt> pending, TransferResult result) {
            this.plan = plan;
            this.receipts = new ArrayList<>();
            this.pending = List.copyOf(pending);
            this.result = result;
        }
    }

    final List<TransferPlan> started = new ArrayList<>();
    final LinkedList<Script> scripts = new LinkedList<>();
    final LinkedHashMap<Object, Run> runs = new LinkedHashMap<>();
    int advances;
    int cancels;
    long nextId = 1L;

    void enqueue(Script script) {
        scripts.addLast(script);
    }

    @Override
    public Object start(TransferPlan plan, long tick) {
        started.add(plan);
        Script script = scripts.isEmpty() ? successScript() : scripts.removeFirst();
        List<TransferReceipt> receipts = List.copyOf(script.receipts.apply(plan));
        TransferResult result = new TransferResult(plan.planId(), script.status, receipts, script.errorCode,
                "rts.automation.storage.flow.result." + script.status.name().toLowerCase(), tick);
        Run run = new Run(plan, receipts, result);
        Object handle = "run-" + nextId++;
        runs.put(handle, run);
        return handle;
    }

    private Script successScript() {
        return new Script(TransferStatus.COMPLETED, "", plan -> {
            List<TransferReceipt> receipts = new ArrayList<>();
            long seq = nextId++;
            for (TransferStep step : plan.steps()) {
                receipts.add(StorageFlowOrchestratorTest.receipt("success-" + seq + "-" + step.index(), step.index(),
                        step.key(), step.amount(), step.amount(), 0, ReceiptState.CONFIRMED, plan.createdAtTick()));
            }
            return receipts;
        });
    }

    @Override
    public void advance(Object run, long tick) {
        advances++;
        Run found = run(run);
        found.receipts.addAll(found.pending);
    }

    @Override
    public List<TransferReceipt> receipts(Object run) {
        return run(run).receipts;
    }

    @Override
    public Optional<TransferResult> result(Object run) {
        return Optional.ofNullable(run(run).result);
    }

    @Override
    public TransferResult cancel(Object run, String reasonKey, long tick) {
        cancels++;
        Run found = run(run);
        return new TransferResult(found.plan.planId(), TransferStatus.CANCELLED, List.of(), "RTS-INT-017",
                "rts.automation.storage.flow.result.cancelled", tick);
    }

    private Run run(Object handle) {
        Run found = runs.get(handle);
        if (found == null) throw new IllegalArgumentException("unknown fake run");
        return found;
    }
}
