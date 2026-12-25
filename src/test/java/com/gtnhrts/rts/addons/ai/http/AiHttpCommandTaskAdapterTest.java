package com.gtnhrts.rts.addons.ai.http;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.core.command.CommandBus;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
final class AiHttpCommandTaskAdapterTest {
    private static final class Commands implements CommandBus {
        final List<RtsCommand> executed = new ArrayList<>(); CommandResult result; RuntimeException failure;
        public CommandResult execute(RtsCommand c) { executed.add(c); if (failure != null) throw failure; return result == null ? new CommandResult(c.id(), true, "RTS-CMD-001", "rts.core.command.ok", Map.of(), 1) : result; }
        public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }
    private static final class Tasks implements TaskService {
        final List<TaskSpec> created = new ArrayList<>(); final Deque<TaskOutcome> createOutcomes = new ArrayDeque<>();
        final List<TaskView> views = new ArrayList<>(); final List<String> calls = new ArrayList<>(); TaskOutcome cancelOutcome;
        public TaskOutcome create(TaskSpec spec) {
            created.add(spec); calls.add("create:" + spec.kind().id());
            TaskOutcome o = createOutcomes.poll(); if (o != null) return o;
            return new TaskOutcome(true, TaskId.of(new UUID(0, 100)), TaskAction.CREATE, TaskState.READY, 1, null);
        }
        public TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision) {
            calls.add("apply:" + action + ":" + id.canonical() + ":" + expectedRevision);
            if (cancelOutcome != null) return cancelOutcome;
            return new TaskOutcome(true, id, action, TaskState.CANCELLED, expectedRevision + 1, null);
        }
        public TaskOutcome reorder(TaskId parentOrNull, List<TaskId> orderedChildren, long expectedRevision) { throw new UnsupportedOperationException(); }
        public Optional<TaskView> find(TaskId id) { return views.stream().filter(v -> v.id().equals(id)).findFirst(); }
        public List<TaskView> list(TaskFilter filter) { return List.copyOf(views); }
        public TaskGroup rootGroup() { throw new UnsupportedOperationException(); }
        public TaskGroup group(TaskId parentId) { throw new UnsupportedOperationException(); }
    }
    private static ToolCallRequest request(String id, String tool, String target, long qty, Map<String, String> args, Map<String, String> plan) {
        return new ToolCallRequest(id, "call-" + id, tool, target, qty, "global", args, plan, "http-user", "http-session");
    }
    private static TaskView view(long id, TaskState state, long rev) {
        TaskId tid = TaskId.of(new UUID(0, id)); TaskSpec spec = new TaskSpec(TaskKind.of("ai.walk_to"), "rts.ai.http.task.walk_to", null, Map.of());
        return new TaskView(tid, spec, state, new TaskProgress(0, 1, "rts.ai.http.task.detail"), rev, null, List.of(), null);
    }
    @Test void readonlyLegacyUsesCommandBusWithNormalizedDtoAiHttpOriginAndStableId() {
        Commands bus = new Commands(); Tasks service = new Tasks(); AiHttpCommandTaskAdapter adapter = new AiHttpCommandTaskAdapter(bus, service);
        LegacyToolRoutes.Mapping search = LegacyToolRoutes.require("search_items");
        var dto = search.dto(Map.of("query", "gear", "limit", "25"));
        var req = request("r1", "ai.read", "assembled-output", 1, dto.args(), Map.of("legacyName", "search_items"));
        var receipt = adapter.submit(req, "r1");
        assertEquals(true, receipt.accepted()); assertEquals(ToolRequestState.SUCCEEDED, receipt.state()); assertEquals("RTS-CMD-001", receipt.code());
        assertEquals(1, bus.executed.size()); assertEquals(0, service.created.size());
        RtsCommand cmd = bus.executed.get(0); assertEquals("query.items.search", cmd.name()); assertEquals(CommandOrigin.AI_HTTP, cmd.origin()); assertEquals("http-user", cmd.actor());
        assertEquals("gear", cmd.args().get("query")); assertEquals("25", cmd.args().get("limit")); assertEquals("r1", cmd.args().get("requestId")); assertEquals("search_items", cmd.args().get("legacyTool"));
        adapter.submit(req, "r1"); assertEquals(bus.executed.get(0).id(), bus.executed.get(1).id());
        var direct = adapter.submit(request("r2", "ai.write", "target", 2, Map.of("mode", "safe"), Map.of()), "r2");
        assertEquals("ai.write", bus.executed.get(2).name()); assertEquals("2", bus.executed.get(2).args().get("quantity")); assertEquals(true, direct.accepted());
    }
    @Test void legacyWritesUseTaskServiceOnceAndMapOnlyRealTaskReceipts() {
        Commands bus = new Commands(); Tasks service = new Tasks(); AiHttpCommandTaskAdapter adapter = new AiHttpCommandTaskAdapter(bus, service);
        var dto = LegacyToolRoutes.require("start_craft").dto(Map.of("recipe", "gears", "quantity", "3"));
        var req = request("w1", "ai.write", "assembler-1", 3, dto.args(), Map.of("legacyName", "start_craft", "taskKind", "start_craft"));
        ToolGateway.Receipt submitted = adapter.submit(req, "w1");
        assertEquals(true, submitted.accepted()); assertEquals(ToolRequestState.UNCERTAIN, submitted.state(), "accepted READY task is not completed");
        assertEquals(0, bus.executed.size()); assertEquals(1, service.created.size()); TaskSpec spec = service.created.get(0);
        assertEquals("ai.start_craft", spec.kind().id()); assertEquals("rts.ai.http.task.start_craft", spec.titleKey()); assertEquals("gears", spec.params().get("recipe")); assertEquals("assembler-1", spec.params().get("target")); assertEquals("w1", spec.params().get("requestId"));
        service.createOutcomes.add(new TaskOutcome(true, TaskId.of(new UUID(0, 1)), TaskAction.CREATE, TaskState.COMPLETED, 2, null));
        assertEquals(ToolRequestState.SUCCEEDED, adapter.submit(req, "w1").state());
        service.createOutcomes.add(new TaskOutcome(false, null, TaskAction.CREATE, TaskState.FAILED, 0, new TaskFailure("RTS-TASK-001", "rts.task.failed", Map.of(), false)));
        ToolGateway.Receipt failed = adapter.submit(req, "w1"); assertEquals(false, failed.accepted()); assertEquals(ToolRequestState.FAILED, failed.state()); assertEquals("RTS-TASK-001", failed.code());
        service.createOutcomes.add(new TaskOutcome(true, TaskId.of(new UUID(0, 2)), TaskAction.CREATE, TaskState.FAILED, 2, null));
        ToolGateway.Receipt terminalFailed = adapter.submit(req, "w1"); assertEquals(false, terminalFailed.accepted()); assertEquals(ToolRequestState.FAILED, terminalFailed.state()); assertEquals("TASK_FAILED", terminalFailed.code());
        assertEquals(0, bus.executed.size()); assertEquals(4, service.created.size()); assertEquals("w1", req.requestId());
    }
    @Test void stopAllOnlyCancelsExistingActiveTasksAndNeverCreatesCommands() {
        Commands bus = new Commands(); Tasks service = new Tasks(); AiHttpCommandTaskAdapter adapter = new AiHttpCommandTaskAdapter(bus, service);
        service.views.add(view(1, TaskState.RUNNING, 7)); service.views.add(view(2, TaskState.COMPLETED, 9)); service.views.add(view(3, TaskState.WAITING, 4));
        var req = request("stop-1", "ai.control", "local-player", 1, Map.of(), Map.of("legacyName", "stop_all", "command", "command.control:stop_all"));
        ToolGateway.Receipt stopped = adapter.submit(req, "stop-1");
        assertEquals(true, stopped.accepted()); assertEquals(ToolRequestState.SUCCEEDED, stopped.state()); assertEquals("STOPPED", stopped.code());
        assertEquals(List.of("apply:CANCEL:" + new UUID(0, 1) + ":7", "apply:CANCEL:" + new UUID(0, 3) + ":4"), service.calls);
        assertTrue(service.created.isEmpty()); assertTrue(bus.executed.isEmpty());
        service.views.removeIf(v -> !v.state().isTerminal());
        ToolGateway.Receipt noop = adapter.submit(req, "stop-1"); assertEquals(ToolRequestState.SUCCEEDED, noop.state()); assertEquals("STOP_NOOP", noop.code()); assertTrue(service.created.isEmpty()); assertTrue(bus.executed.isEmpty());
        service.views.add(view(4, TaskState.RUNNING, 1)); service.cancelOutcome = new TaskOutcome(false, TaskId.of(new UUID(0, 4)), TaskAction.CANCEL, TaskState.RUNNING, 1, new TaskFailure("RTS-TASK-003", "rts.task.failed", Map.of(), false));
        assertEquals(false, adapter.submit(req, "stop-1").accepted()); assertTrue(service.created.isEmpty()); assertTrue(bus.executed.isEmpty());
    }
    @Test void busRejectionAndExceptionsNeverMasqueradeAsSuccess() {
        Commands bus = new Commands(); Tasks service = new Tasks(); AiHttpCommandTaskAdapter adapter = new AiHttpCommandTaskAdapter(bus, service);
        var req = request("r3", "ai.read", "x", 1, Map.of(), Map.of("legacyName", "get_status"));
        CommandId id = new CommandId(UUID.nameUUIDFromBytes(("rts-ai-http:r3").getBytes(StandardCharsets.UTF_8)));
        bus.result = new CommandResult(id, false, "RTS-RUN-001", "rts.core.command.denied", Map.of(), 0);
        ToolGateway.Receipt rejected = adapter.submit(req, "r3"); assertEquals(false, rejected.accepted()); assertEquals(ToolRequestState.FAILED, rejected.state()); assertEquals("RTS-RUN-001", rejected.code());
        bus.failure = new IllegalStateException("main-thread-required"); assertThrows(IllegalStateException.class, () -> adapter.submit(req, "r3"));
        assertEquals(false, adapter.submit(request("r4", "ai.read", "x", 1, Map.of(), Map.of()), "wrong-id").accepted());
    }
}
