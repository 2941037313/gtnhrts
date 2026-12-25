package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** UI-side command dedupe and timeout tracker; it never submits or retries commands itself. */
public final class CommandTracker {
    public static final String CODE_REJECTED = "RTS-UI-003";
    public static final String CODE_UNKNOWN_OUTCOME = "RTS-UI-008";
    public record BeginOutcome(boolean started, String code, String messageKey, PendingCommand command) {}
    public enum ResultOutcome { ACCEPTED_PENDING, COMPLETED, DISCARDED_STALE, DISCARDED_UNKNOWN, ALREADY_COMPLETED }
    private final long timeoutTicks;
    private final DiagnosticSink diagnostics;
    private final Map<String, PendingCommand> entries = new LinkedHashMap<>();
    public CommandTracker(UiRuntimeConfig config, DiagnosticSink diagnostics) {
        this.timeoutTicks = Objects.requireNonNull(config).commandTimeoutTicks(); this.diagnostics = Objects.requireNonNull(diagnostics);
    }
    public BeginOutcome begin(UiCommand command, long tick, long currentRevision) {
        Objects.requireNonNull(command); if (tick < 0L || currentRevision < 0L) throw new IllegalArgumentException("tick/revision");
        PendingCommand old = entries.get(command.requestId());
        if (old != null) {
            RuntimeDiag.emit(diagnostics, CODE_REJECTED, "rts.ui.runtime.requestPending", RuntimeDiag.fields("requestId", command.requestId()));
            return new BeginOutcome(false, CODE_REJECTED, "rts.ui.runtime.requestPending", old);
        }
        long deadline = tick > Long.MAX_VALUE - timeoutTicks ? Long.MAX_VALUE : tick + timeoutTicks;
        PendingCommand p = new PendingCommand(command.requestId(), command, tick, deadline, currentRevision, true, null);
        entries.put(p.requestId(), p); return new BeginOutcome(true, "", "", p);
    }
    public ResultOutcome onResult(UiResult result, long currentRevision) {
        if (result == null) return ResultOutcome.DISCARDED_UNKNOWN;
        PendingCommand p = entries.get(result.requestId());
        if (p == null) { stale("rts.ui.runtime.outcomeUnknown", result.requestId()); return ResultOutcome.DISCARDED_UNKNOWN; }
        if (!p.pending()) { stale("rts.ui.runtime.outcomeUnknown", result.requestId()); return ResultOutcome.ALREADY_COMPLETED; }
        if (currentRevision != p.expectedRevision() || (result.nextRevision() != null && !result.nextRevision().isEmpty()
                && !Long.toString(p.expectedRevision()).equals(result.nextRevision()))) {
            stale("rts.ui.runtime.outcomeUnknown", result.requestId()); return ResultOutcome.DISCARDED_STALE;
        }
        if (result.pending()) {
            entries.put(p.requestId(), new PendingCommand(p.requestId(), p.command(), p.submittedAtTick(), p.deadlineTick(), p.expectedRevision(), true, result));
            return ResultOutcome.ACCEPTED_PENDING;
        }
        entries.put(p.requestId(), new PendingCommand(p.requestId(), p.command(), p.submittedAtTick(), p.deadlineTick(), p.expectedRevision(), false, result));
        return ResultOutcome.COMPLETED;
    }
    private void stale(String key, String requestId) { RuntimeDiag.emit(diagnostics, CODE_UNKNOWN_OUTCOME, key, RuntimeDiag.fields("requestId", requestId)); }
    /** Marks overdue pending commands as failed unknown outcome and returns only newly settled entries. */
    public List<PendingCommand> tick(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        List<PendingCommand> settled = new ArrayList<>();
        for (PendingCommand p : new ArrayList<>(entries.values())) {
            if (p.pending() && tick >= p.deadlineTick()) {
                UiResult timeout = new UiResult(p.requestId(), false, CODE_UNKNOWN_OUTCOME, "rts.ui.runtime.outcomeUnknown", false, null, null);
                PendingCommand done = new PendingCommand(p.requestId(), p.command(), p.submittedAtTick(), p.deadlineTick(), p.expectedRevision(), false, timeout);
                entries.put(p.requestId(), done); settled.add(done);
                RuntimeDiag.emit(diagnostics, CODE_UNKNOWN_OUTCOME, "rts.ui.runtime.outcomeUnknown", RuntimeDiag.fields("requestId", p.requestId()));
            }
        }
        return List.copyOf(settled);
    }
    public Optional<PendingCommand> find(String requestId) { return Optional.ofNullable(entries.get(requestId)); }
    public boolean hasPending() { return entries.values().stream().anyMatch(PendingCommand::pending); }
    public List<PendingCommand> all() {
        List<PendingCommand> list = new ArrayList<>(entries.values()); list.sort(Comparator.comparing(PendingCommand::requestId)); return List.copyOf(list);
    }
}
