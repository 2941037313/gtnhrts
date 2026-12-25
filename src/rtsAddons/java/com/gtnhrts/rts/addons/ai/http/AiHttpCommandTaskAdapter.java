package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.addons.ai.core.ToolGateway;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.core.command.CommandBus;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Thin P132 write gateway backed by the real P015 CommandBus and P018 TaskService interfaces.
 * Caller must serialize invocations onto the game's main thread; never invokes legacy executors or world code.
 */
public final class AiHttpCommandTaskAdapter implements ToolGateway.CommandGateway {
    private final CommandBus commands; private final TaskService tasks;
    public AiHttpCommandTaskAdapter(CommandBus commands, TaskService tasks) {
        this.commands = Objects.requireNonNull(commands, "commands"); this.tasks = Objects.requireNonNull(tasks, "tasks");
    }
    @Override public ToolGateway.Receipt submit(ToolCallRequest request, String requestId) {
        Objects.requireNonNull(request, "request"); if (!request.requestId().equals(requestId)) return rejected("REQUEST_MISMATCH");
        LegacyToolRoutes.Mapping legacy = LegacyToolRoutes.find(request.plan().get("legacyName")).orElse(null);
        if (legacy != null && legacy.risk() == com.gtnhrts.rts.api.ext.ai.ToolRisk.CONTROL) return stopAll();
        if (legacy != null && (legacy.risk() == com.gtnhrts.rts.api.ext.ai.ToolRisk.MUTATING || legacy.risk() == com.gtnhrts.rts.api.ext.ai.ToolRisk.DESTRUCTIVE))
            return createTask(legacy, request, requestId);
        return executeCommand(legacy, request, requestId);
    }
    private ToolGateway.Receipt executeCommand(LegacyToolRoutes.Mapping legacy, ToolCallRequest request, String requestId) {
        LinkedHashMap<String, String> args = commandArgs(request, requestId, legacy);
        String name = legacy == null ? request.tool() : legacy.targetCommand();
        if (!name.matches("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+")) return rejected("COMMAND_NAME_INVALID");
        CommandId id = new CommandId(UUID.nameUUIDFromBytes(("rts-ai-http:" + requestId).getBytes(StandardCharsets.UTF_8)));
        CommandResult result;
        try { result = commands.execute(new RtsCommand(id, name, args, CommandOrigin.AI_HTTP, request.playerId())); }
        catch (RuntimeException failure) { throw failure; }
        if (result == null) return new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "COMMAND_NO_RECEIPT");
        if (!result.accepted()) return new ToolGateway.Receipt(false, ToolRequestState.FAILED, safe(result.code(), "COMMAND_REJECTED"));
        return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, result.code());
    }
    private ToolGateway.Receipt createTask(LegacyToolRoutes.Mapping legacy, ToolCallRequest request, String requestId) {
        LinkedHashMap<String, String> params = commandArgs(request, requestId, legacy);
        final TaskKind kind; try { kind = TaskKind.of("ai." + legacy.taskKind()); } catch (RuntimeException bad) { return rejected("TASK_KIND_INVALID"); }
        TaskOutcome outcome = tasks.create(new TaskSpec(kind, "rts.ai.http.task." + legacy.taskKind(), null, params));
        if (outcome == null) return new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "TASK_NO_RECEIPT");
        if (!outcome.accepted()) return new ToolGateway.Receipt(false, ToolRequestState.FAILED, outcome.failure() == null ? "TASK_REJECTED" : outcome.failure().code());
        return switch (outcome.state()) {
            case COMPLETED -> new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "TASK_COMPLETED");
            case FAILED -> new ToolGateway.Receipt(false, ToolRequestState.FAILED, outcome.failure() == null ? "TASK_FAILED" : outcome.failure().code());
            case CANCELLED -> new ToolGateway.Receipt(false, ToolRequestState.FAILED, "TASK_CANCELLED");
            default -> new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "TASK_SUBMITTED");
        };
    }
    /** CONTROL stop_all only cancels existing nonterminal tasks; never creates a task or command. */
    private ToolGateway.Receipt stopAll() {
        List<TaskView> all = tasks.list(TaskFilter.all());
        if (all == null) return new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "STOP_UNKNOWN");
        boolean any = false, uncertain = false;
        for (TaskView view : all) {
            if (view == null) return new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "STOP_UNKNOWN");
            if (view.state().isTerminal()) continue; any = true;
            TaskOutcome out = tasks.apply(view.id(), TaskAction.CANCEL, view.revision());
            if (out == null) return new ToolGateway.Receipt(true, ToolRequestState.UNCERTAIN, "STOP_UNKNOWN");
            if (!out.accepted()) return new ToolGateway.Receipt(false, ToolRequestState.FAILED,
                    out.failure() == null ? "STOP_REJECTED" : out.failure().code());
            if (out.state() != TaskState.CANCELLED) uncertain = true;
        }
        if (!any) return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "STOP_NOOP");
        return new ToolGateway.Receipt(true, uncertain ? ToolRequestState.UNCERTAIN : ToolRequestState.SUCCEEDED, uncertain ? "STOP_UNVERIFIED" : "STOPPED");
    }
    private static LinkedHashMap<String, String> commandArgs(ToolCallRequest request, String requestId, LegacyToolRoutes.Mapping legacy) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>(request.args());
        out.putIfAbsent("target", request.target()); out.putIfAbsent("quantity", Long.toString(request.quantity()));
        out.putIfAbsent("scope", request.scope()); out.putIfAbsent("requestId", requestId);
        if (legacy != null) out.putIfAbsent("legacyTool", legacy.legacyName());
        return out;
    }
    private static ToolGateway.Receipt rejected(String code) { return new ToolGateway.Receipt(false, ToolRequestState.FAILED, code); }
    private static String safe(String code, String fallback) { return code == null || code.isBlank() ? fallback : code; }
}
