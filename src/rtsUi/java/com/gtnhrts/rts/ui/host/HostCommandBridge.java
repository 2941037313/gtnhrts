package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.core.runtime.CommandTracker;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The only UI command exit. Uses P104 CommandTracker for dedupe/timeouts and P015 CommandBus for
 * acceptance only; never executes, retries, displays tokens or logs command arguments.
 */
public final class HostCommandBridge {
    private final UiRuntime runtime; private final CommandBus bus; private final DiagnosticSink diagnostics;
    private final ConcurrentLinkedQueue<UiResult> incoming = new ConcurrentLinkedQueue<>();
    private final java.util.Set<String> synchronous;
    private final UUID session = UUID.randomUUID();
    private long currentTick;
    public HostCommandBridge(UiRuntime runtime, CommandBus bus, DiagnosticSink diagnostics) {
        this(runtime, bus, diagnostics, java.util.Set.of());
    }
    public HostCommandBridge(UiRuntime runtime, CommandBus bus, DiagnosticSink diagnostics, java.util.Set<String> synchronous) {
        this.synchronous = java.util.Set.copyOf(synchronous);
        this.runtime = Objects.requireNonNull(runtime); this.bus = Objects.requireNonNull(bus); this.diagnostics = Objects.requireNonNull(diagnostics);
    }
    public synchronized long currentTick() { return currentTick; }
    public synchronized UiResult submit(UiCommand command) {
        Objects.requireNonNull(command, "command");
        CommandTracker.BeginOutcome begin = runtime.commands().begin(command, currentTick, runtime.revisionNumber());
        if (!begin.started()) return new UiResult(command.requestId(), false, begin.code(), begin.messageKey(), false, null, null);
        UiResult rejected = null; RtsCommand converted = null; Map<String, String> attributes = new LinkedHashMap<>();
        try {
            if (command.origin() != CommandOrigin.PLAYER_UI && command.origin() != CommandOrigin.HOTKEY)
                throw new IllegalArgumentException("originNotUi");
            converted = toRts(command);
            if (command.dryRun()) attributes.put("dryRun", "true");
            if (command.confirmToken() != null) attributes.put("confirmToken", command.confirmToken());
        } catch (RuntimeException invalid) { rejected = reject(command.requestId(), "rts.ui.host.inputError"); }
        if (rejected != null || converted == null) { rejected = rejected == null ? reject(command.requestId(), "rts.ui.host.inputError") : rejected; runtime.commands().onResult(rejected, runtime.revisionNumber()); return rejected; }
        UiResult result;
        try {
            CommandResult wire = bus.execute(converted, attributes);
            if (wire == null) throw new IllegalStateException("no command result");
            Map<String, Object> data = new LinkedHashMap<>(); data.putAll(wire.data());
            // Only explicit synchronous commands complete here. Other acknowledgements remain pending.
            result = new UiResult(command.requestId(), wire.accepted(), wire.code(), wire.messageKey(),
                    wire.accepted() && !synchronous.contains(command.type()), null, data);
        } catch (RuntimeException failed) {
            result = reject(command.requestId(), "rts.ui.host.inputError");
        }
        runtime.commands().onResult(result, runtime.revisionNumber());
        return result;
    }
    private RtsCommand toRts(UiCommand command) {
        Map<String, String> args = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : command.args().entrySet()) {
            Object value = entry.getValue();
            if (value == null) continue;
            if (value instanceof String || value instanceof Integer || value instanceof Long || value instanceof Boolean || value instanceof Double || value instanceof Float || value instanceof Enum<?>) args.put(entry.getKey(), String.valueOf(value));
            else throw new IllegalArgumentException("unsupported argument");
        }
        CommandId id;
        try { id = CommandId.parse(command.requestId()); }
        catch (RuntimeException notUuid) { id = CommandId.of(UUID.nameUUIDFromBytes(("gtnhrts-ui:" + session + ":" + command.requestId()).getBytes(StandardCharsets.UTF_8))); }
        return new RtsCommand(id, command.type(), args, command.origin(), "ui");
    }
    /** Thread-safe handoff of asynchronous results; applied to P104 only on the client tick thread. */
    public void acceptResult(UiResult result) { if (result != null) incoming.add(result); }
    public synchronized List<PendingCommand> tick(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        currentTick = tick;
        List<PendingCommand> settled = runtime.tick(tick);
        UiResult result; while ((result = incoming.poll()) != null) runtime.commands().onResult(result, runtime.revisionNumber());
        return settled;
    }
    private UiResult reject(String requestId, String messageKey) {
        String code = CommandTracker.CODE_REJECTED;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.host", code, Severity.WARN, messageKey, "ui-host", Map.of("requestId", requestId, "reason", "invalidCommand"), null, null)); } catch (RuntimeException ignored) { }
        return new UiResult(requestId, false, code, messageKey, false, null, null);
    }
}
