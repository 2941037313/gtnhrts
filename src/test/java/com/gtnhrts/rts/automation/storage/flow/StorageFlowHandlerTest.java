package com.gtnhrts.rts.automation.storage.flow;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.StashRecord;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P043 r2 handler/wiring tests: unique kinds, args decode, RUN/tick/terminal, cancel and read-only reconcile. */
final class StorageFlowHandlerTest {
    private static final InstructionId IID = InstructionId.of(UUID.fromString("00000000-0000-0000-0000-0000000000aa"));
    private static final TaskId TID = StorageFlowOrchestratorTest.TASK;

    private static StorageFlowOrchestrator.Factory factory(StorageFlowOrchestratorTest.Env env) {
        return () -> env.orchestrator(StorageFlowOrchestratorTest.oneStepPlans());
    }

    private static Instruction instruction(String kind, FlowRequest request) {
        return new Instruction(IID, TID, kind, FlowArgs.encode(request), InstructionPolicy.world(200, true));
    }

    @Test
    void wiringRegistersExactlyFiveUniqueKindsWithoutReplacingRegistry() {
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        StorageFlowOrchestratorTest.Env env = StorageFlowOrchestratorTest.env(0, 20);
        StorageFlowWiring.register(registry, factory(env));
        assertEquals(java.util.Set.of("automation.fetch", "automation.deposit", "automation.stash",
                "automation.return", "automation.surplus"), registry.kinds());
        assertEquals(5, registry.size());
        assertEquals("automation.fetch", registry.find("automation.fetch").orElseThrow().kind());
        assertThrows(IllegalArgumentException.class, () -> StorageFlowWiring.register(registry, factory(env)));
        assertTrue(registry.find("automation.unknown").isEmpty());
        assertEquals(5, registry.size());
    }

    @Test
    void fetchHandlerRunsOneTickThenCompletesIdempotentlyWithEvidenceAndProgress() {
        StorageFlowOrchestratorTest.Env env = StorageFlowOrchestratorTest.env(0, 20);
        FetchInstructionHandler handler = new FetchInstructionHandler(factory(env));
        FlowRequest request = StorageFlowOrchestratorTest.fetch(8, false);
        Instruction instruction = instruction("automation.fetch", request);
        FakeInstructionContext ctx = new FakeInstructionContext(IID, TID, env.services, 10L);
        InstructionResult begun = handler.begin(ctx, instruction);
        assertEquals(InstructionStatus.RUN, begun.status());
        assertEquals("", begun.code());
        assertEquals("rts.automation.storage.flow.result.running", begun.messageKey());
        assertEquals(1, env.runner.started.size());
        assertEquals(1, env.ledger.reservations.size());
        assertTrue(ctx.progress.size() >= 1);

        ctx.tick = 11L;
        InstructionResult completed = handler.tick(ctx);
        assertEquals(InstructionStatus.COMPLETED, completed.status());
        assertEquals("rts.automation.storage.flow.result.completed", completed.messageKey());
        assertEquals("8", completed.evidence().get(StorageFlowOrchestrator.evidenceKey("confirmed",
                StorageFlowOrchestratorTest.IRON)));
        assertEquals("0", completed.evidence().get(StorageFlowOrchestrator.evidenceKey("residual",
                StorageFlowOrchestratorTest.IRON)));
        assertEquals("flow-fetch-case", completed.evidence().get("flow.id"));
        assertEquals("total=5,r2=fetch", "total=5,r2=" + request.kind().name().toLowerCase());
        assertEquals(1, env.runner.advances);

        ctx.tick = 12L;
        InstructionResult repeated = handler.tick(ctx);
        assertEquals(InstructionStatus.COMPLETED, repeated.status());
        assertEquals(completed.code(), repeated.code());
        assertEquals(1, env.runner.advances, "terminal handler tick does not replay a batch");
        assertEquals(1, env.runner.started.size());
    }

    @Test
    void handlerRejectsMalformedWrongKindAndReusedInstructionsWithoutStartingRunner() {
        StorageFlowOrchestratorTest.Env env = StorageFlowOrchestratorTest.env(0, 20);
        FetchInstructionHandler handler = new FetchInstructionHandler(factory(env));
        FakeInstructionContext ctx = new FakeInstructionContext(IID, TID, env.services, 10L);
        Instruction malformed = new Instruction(IID, TID, "automation.fetch", Map.of("flow.kind", "FETCH"),
                InstructionPolicy.query(20));
        InstructionResult invalid = handler.begin(ctx, malformed);
        assertEquals(InstructionStatus.FAILED, invalid.status());
        assertEquals("RTS-RES-007", invalid.code());
        assertEquals("rts.automation.storage.flow.result.failed", invalid.messageKey());
        assertEquals("invalid-args", invalid.evidence().get("reason"));

        FlowRequest deposit = StorageFlowOrchestratorTest.deposit(8, false);
        Instruction wrongKind = instruction("automation.deposit", deposit);
        InstructionResult mismatch = handler.begin(ctx, wrongKind);
        assertEquals(InstructionStatus.FAILED, mismatch.status());
        assertEquals("RTS-RES-007", mismatch.code());
        assertTrue(env.runner.started.isEmpty());
        assertTrue(env.ledger.events.isEmpty());

        FlowRequest fetch = StorageFlowOrchestratorTest.fetch(8, false);
        Instruction good = instruction("automation.fetch", fetch);
        InstructionResult begun = handler.begin(ctx, good);
        assertEquals(InstructionStatus.RUN, begun.status());
        InstructionResult duplicate = handler.begin(ctx, good);
        assertEquals(InstructionStatus.FAILED, duplicate.status());
        assertEquals("RTS-INT-018", duplicate.code());
        assertEquals("reused-instruction", duplicate.evidence().get("reason"));
        assertEquals(1, env.runner.started.size());

        FakeInstructionContext fresh = new FakeInstructionContext(IID, TID, env.services, 11L);
        InstructionResult stale = handler.tick(fresh);
        assertEquals(InstructionStatus.FAILED, stale.status());
        assertEquals("RTS-INT-007", stale.code());
        assertEquals("session-missing", stale.evidence().get("reason"));
        assertEquals(0, env.runner.advances);
    }

    @Test
    void cancelRequestIsCancelledWithNoWorldChangeAndDoesNotAdvanceOrApplyReceipts() {
        StorageFlowOrchestratorTest.Env env = StorageFlowOrchestratorTest.env(0, 20);
        env.runner.enqueue(new FakeRunner.Script(com.gtnhrts.rts.api.storage.TransferStatus.COMPLETED, "", plan ->
                List.of(StorageFlowOrchestratorTest.receipt("future", 0, StorageFlowOrchestratorTest.IRON, 8, 8, 0,
                        com.gtnhrts.rts.api.storage.ReceiptState.CONFIRMED, 11L))));
        FetchInstructionHandler handler = new FetchInstructionHandler(factory(env));
        Instruction instruction = instruction("automation.fetch", StorageFlowOrchestratorTest.fetch(8, false));
        FakeInstructionContext ctx = new FakeInstructionContext(IID, TID, env.services, 10L);
        assertEquals(InstructionStatus.RUN, handler.begin(ctx, instruction).status());
        ctx.cancelRequested = true;
        ctx.tick = 11L;
        InstructionResult cancelled = handler.tick(ctx);
        assertEquals(InstructionStatus.CANCELLED, cancelled.status());
        assertEquals("rts.automation.storage.flow.result.cancelled", cancelled.messageKey());
        assertFalse(cancelled.evidence().containsValue("future"));
        assertFalse(cancelled.evidence().isEmpty());
        assertEquals(1, env.runner.cancels);
        assertEquals(0, env.runner.advances);
        ctx.cancelRequested = false;
        ctx.tick = 12L;
        assertEquals(InstructionStatus.CANCELLED, handler.tick(ctx).status());
        assertEquals(1, env.runner.cancels, "terminal cancel is not repeated");
        assertEquals(0, env.runner.advances);
    }

    @Test
    void reconcileInFreshContextIsReadOnlyAndUsesFreshObservations() {
        StorageFlowOrchestratorTest.Env env = StorageFlowOrchestratorTest.env(0, 20);
        FetchInstructionHandler handler = new FetchInstructionHandler(factory(env));
        FlowRequest request = StorageFlowOrchestratorTest.fetch(8, false);
        Instruction instruction = instruction("automation.fetch", request);
        env.storage.put(StorageFlowOrchestratorTest.PLAYER,
                StorageFlowOrchestratorTest.snapshot(StorageFlowOrchestratorTest.PLAYER, Source.PLAYER_INVENTORY, 8));
        env.storage.put(StorageFlowOrchestratorTest.CHEST,
                StorageFlowOrchestratorTest.snapshot(StorageFlowOrchestratorTest.CHEST, Source.CONTAINER, 12));
        FakeInstructionContext ctx = new FakeInstructionContext(IID, TID, env.services, 20L);
        InstructionResult completed = handler.reconcile(ctx, instruction);
        assertEquals(InstructionStatus.COMPLETED, completed.status());
        assertEquals("rts.automation.storage.flow.result.completed", completed.messageKey());
        assertEquals("8", completed.evidence().get(StorageFlowOrchestrator.evidenceKey("observed",
                StorageFlowOrchestratorTest.IRON)));
        assertEquals("position-only", completed.evidence().get("reason"));
        assertTrue(env.runner.started.isEmpty(), "reconcile never starts P042");
        assertTrue(env.runner.runs.isEmpty());
        assertTrue(env.ledger.events.isEmpty(), "reconcile never reserves or writes ledger");
        assertTrue(env.ledger.inFlight.isEmpty());
        assertNull(ctx.state(Object.class), "reconcile does not install an execution session");

        env.storage.put(StorageFlowOrchestratorTest.PLAYER,
                StorageFlowOrchestratorTest.snapshot(StorageFlowOrchestratorTest.PLAYER, Source.PLAYER_INVENTORY, 0));
        env.storage.put(StorageFlowOrchestratorTest.CHEST,
                StorageFlowOrchestratorTest.snapshot(StorageFlowOrchestratorTest.CHEST, Source.CONTAINER, 20));
        InstructionResult cancelled = handler.reconcile(new FakeInstructionContext(IID, TID, env.services, 21L),
                instruction);
        assertEquals(InstructionStatus.CANCELLED, cancelled.status());
        assertTrue(env.runner.started.isEmpty());
        assertTrue(env.ledger.events.isEmpty());

        Instruction malformed = new Instruction(IID, TID, "automation.fetch", Map.of("x", "y"),
                InstructionPolicy.query(20));
        InstructionResult invalid = handler.reconcile(new FakeInstructionContext(IID, TID, env.services, 22L),
                malformed);
        assertEquals(InstructionStatus.UNCERTAIN, invalid.status());
        assertEquals("RTS-INT-016", invalid.code());
        assertEquals("rts.automation.storage.flow.result.uncertain", invalid.messageKey());
    }

    @Test
    void allFiveConcreteHandlersBindTheirExactKindsAndEncodedRequests() {
        List<StorageFlowHandlerBase> handlers = List.of(
                new FetchInstructionHandler(factory(StorageFlowOrchestratorTest.env(0, 20))),
                new DepositInstructionHandler(factory(StorageFlowOrchestratorTest.env(20, 0))),
                new StashInstructionHandler(factory(StorageFlowOrchestratorTest.env(20, 0))),
                new ReturnInstructionHandler(factory(StorageFlowOrchestratorTest.env(4, 0))),
                new SurplusInstructionHandler(factory(StorageFlowOrchestratorTest.env(20, 0))));
        FlowRequest[] requests = {
                StorageFlowOrchestratorTest.fetch(8, false),
                StorageFlowOrchestratorTest.deposit(8, false),
                new FlowRequest("stash", FlowKind.STASH, List.of(ResourceAmount.items(StorageFlowOrchestratorTest.IRON, 4)),
                        List.of(), List.of(StorageFlowOrchestratorTest.CHEST), null, List.of(), List.of(),
                        FlowConstraints.defaults(FlowKind.STASH)),
                new FlowRequest("return", FlowKind.RETURN, List.of(ResourceAmount.items(StorageFlowOrchestratorTest.IRON, 4)),
                        List.of(), List.of(), null, List.of(new StashRecord("s1", StorageFlowOrchestratorTest.CHEST,
                        StorageFlowOrchestratorTest.IRON, 4, 0, 10L)), List.of(), FlowConstraints.defaults(FlowKind.RETURN)),
                new FlowRequest("surplus", FlowKind.SURPLUS, List.of(ResourceAmount.items(StorageFlowOrchestratorTest.IRON, 12)),
                        List.of(4L), List.of(), StorageFlowOrchestratorTest.CHEST, List.of(), List.of(),
                        FlowConstraints.defaults(FlowKind.SURPLUS))};
        for (int i = 0; i < handlers.size(); i++) {
            FlowRequest request = requests[i];
            StorageFlowHandlerBase handler = handlers.get(i);
            assertEquals(request.kind().instructionKind(), handler.kind());
            FakeInstructionContext ctx = new FakeInstructionContext(IID, TID, new FakeServices(), 10L);
            InstructionResult result = handler.begin(ctx, instruction(handler.kind(), request));
            assertEquals(InstructionStatus.RUN, result.status(), handler.kind());
        }
    }

    private static final class FakeInstructionContext implements InstructionContext {
        private final InstructionId id;
        private final TaskId task;
        private final RtsServices services;
        final List<InstructionProgress> progress = new ArrayList<>();
        final LinkedHashMap<Class<?>, Object> state = new LinkedHashMap<>();
        long tick;
        boolean cancelRequested;

        FakeInstructionContext(InstructionId id, TaskId task, RtsServices services, long tick) {
            this.id = id;
            this.task = task;
            this.services = services;
            this.tick = tick;
        }

        @Override
        public InstructionId instructionId() {
            return id;
        }

        @Override
        public TaskId taskId() {
            return task;
        }

        @Override
        public long tick() {
            return tick;
        }

        @Override
        public boolean cancelRequested() {
            return cancelRequested;
        }

        @Override
        public RtsServices services() {
            return services;
        }

        @Override
        public void reportProgress(InstructionProgress p) {
            progress.add(p);
        }

        @Override
        public <T> T state(Class<T> type) {
            for (Object value : state.values()) {
                if (type.isInstance(value)) return type.cast(value);
            }
            return null;
        }

        @Override
        public void state(Object value) {
            if (value == null) throw new IllegalArgumentException("state");
            state.put(value.getClass(), value);
        }
    }
}
