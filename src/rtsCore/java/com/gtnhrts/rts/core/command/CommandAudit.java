package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the single whitelist-only audit event for each command invocation. Argument values,
 * attribute values, tokens, chat, addresses and coordinates are never copied into fields. Sink
 * failures are swallowed so auditing can never change a command result or trigger a retry.
 */
public final class CommandAudit {

    private final DiagnosticSink sink;
    private final Clock clock;
    private final String sessionId;

    public CommandAudit(DiagnosticSink sink, Clock clock, String sessionId) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    /**
     * Emits exactly one event. {@code actorType} is derived only from the command origin
     * (player/ai/module/recovery/test); {@code attributeKeys} contains key names only.
     */
    public void emit(RtsCommand command, String argsDigest, List<String> attributeKeys,
            boolean replay, String ownerModuleId, CommandResult result) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(argsDigest, "argsDigest");
        Objects.requireNonNull(attributeKeys, "attributeKeys");
        Objects.requireNonNull(ownerModuleId, "ownerModuleId");
        Objects.requireNonNull(result, "result");
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("command.name", command.name());
        fields.put("command.id", command.id().canonical());
        fields.put("command.origin", command.origin().name());
        fields.put("command.actor", command.actor());
        fields.put("actorType", actorType(command.origin()));
        fields.put("argsDigest", argsDigest);
        fields.put("replay", Boolean.toString(replay));
        fields.put("accepted", Boolean.toString(result.accepted()));
        fields.put("code", result.code());
        fields.put("revision", Long.toString(result.revision()));
        fields.put("attributeKeys", String.join(",", attributeKeys));
        Severity severity = result.accepted() ? Severity.INFO : severityFor(result.code());
        String reasonCode = result.accepted() ? CommandCodes.RTS_CMD_003 : result.code();
        DiagnosticEvent event = new DiagnosticEvent(0L, clock.millis(),
                ownerModuleId.isEmpty() ? "core" : ownerModuleId, reasonCode, severity,
                command.id().canonical(), sessionId, fields, null, null);
        try {
            sink.emit(event);
        } catch (Throwable ignored) {
            // Auditing is best effort at the sink boundary; the command result stays authoritative.
        }
    }

    /** Emits the single ERROR event recorded when startup replay blocks the command log. */
    public void emitReplayBlocked() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("detail", "record_unreadable");
        fields.put("messageKey", CommandCodes.MSG_RECORD_UNREADABLE);
        DiagnosticEvent event = new DiagnosticEvent(0L, clock.millis(), "core",
                CommandCodes.RTS_CORE_016, Severity.ERROR, "command.replay", sessionId,
                fields, null, null);
        try {
            sink.emit(event);
        } catch (Throwable ignored) {
            // A broken sink must not make constructor replay throw.
        }
    }

    private static Severity severityFor(String code) {
        if (CommandCodes.RTS_CORE_013.equals(code) || CommandCodes.RTS_CORE_014.equals(code)
                || CommandCodes.RTS_CORE_015.equals(code)
                || CommandCodes.RTS_CMD_002.equals(code)) {
            return Severity.WARN;
        }
        return Severity.ERROR;
    }

    private static String actorType(CommandOrigin origin) {
        return switch (origin) {
            case PLAYER_UI, HOTKEY, CHAT -> "player";
            case AI_HTTP -> "ai";
            case MODULE -> "module";
            case RECOVERY -> "recovery";
            case TEST -> "test";
        };
    }
}
