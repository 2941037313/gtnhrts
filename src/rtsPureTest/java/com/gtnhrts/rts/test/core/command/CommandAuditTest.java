package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandRecords;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.test.core.command.testkit.FixedClock;
import com.gtnhrts.rts.test.core.command.testkit.FixedIds;
import com.gtnhrts.rts.test.core.command.testkit.InMemoryCommandLog;
import com.gtnhrts.rts.test.core.command.testkit.RecordingSink;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommandAuditTest {

    private static final ScopeId SCOPE = ScopeId.solo("command-audit")
            .player(UUID.fromString("00000000-0000-0000-0000-000000000007"));
    private static final String ACTOR = "00000000-0000-0000-0000-0000000000cc";
    private static final ModuleId OWNER = new ModuleId("audit-owner");
    private static final Set<String> WHITELIST = Set.of(
            "command.name", "command.id", "command.origin", "command.actor", "actorType",
            "argsDigest", "replay", "accepted", "code", "revision", "attributeKeys");

    @Test
    void acceptedAuditContainsOnlyWhitelistedMetadataAndNeverArgumentOrAttributeValues() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("audit.ok", OWNER, (context, command) ->
                new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                        Map.of("echo", "RESULT-DATA-PUBLIC"), 7L));
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink, 42L);
        FixedIds ids = new FixedIds(1L);
        CommandId id = ids.next();
        Map<String, String> args = new LinkedHashMap<>();
        args.put("secretKey", "ARGUMENT-SECRET");
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("zeta", "ATTRIBUTE-SECRET");
        attributes.put("confirmToken", "TOKEN-SECRET");
        RtsCommand command = new RtsCommand(id, "audit.ok", args, CommandOrigin.CHAT, ACTOR);

        CommandResult result = bus.execute(command, attributes);

        assertTrue(result.accepted());
        assertEquals(1, sink.events().size());
        DiagnosticEvent event = sink.events().get(0);
        assertEquals(0L, event.seq());
        assertEquals(12345L, event.atMs());
        assertEquals(OWNER.value(), event.moduleId());
        assertEquals(CommandCodes.RTS_CMD_003, event.reasonCode());
        assertEquals("INFO", event.severity().name());
        assertEquals(id.canonical(), event.operationId());
        assertEquals("audit-session", event.sessionId());
        assertNull(event.exceptionClass());
        assertNull(event.stackRef());
        assertEquals(WHITELIST, event.fields().keySet());
        assertEquals("audit.ok", event.fields().get("command.name"));
        assertEquals(id.canonical(), event.fields().get("command.id"));
        assertEquals("CHAT", event.fields().get("command.origin"));
        assertEquals(ACTOR, event.fields().get("command.actor"));
        assertEquals("player", event.fields().get("actorType"));
        assertEquals(CommandRecords.argsDigest("audit.ok", args), event.fields().get("argsDigest"));
        assertEquals("false", event.fields().get("replay"));
        assertEquals("true", event.fields().get("accepted"));
        assertEquals("", event.fields().get("code"));
        assertEquals("7", event.fields().get("revision"));
        assertEquals("confirmToken,zeta", event.fields().get("attributeKeys"));
        String auditText = event.fields().values().toString();
        assertFalse(auditText.contains("ARGUMENT-SECRET"));
        assertFalse(auditText.contains("ATTRIBUTE-SECRET"));
        assertFalse(auditText.contains("TOKEN-SECRET"));
        assertFalse(auditText.contains("confirmToken="));
        assertFalse(auditText.contains("RESULT-DATA-PUBLIC"));
        String journal = String.join("\n", log.storedLines(SCOPE));
        assertFalse(journal.contains("ARGUMENT-SECRET"));
        assertFalse(journal.contains("ATTRIBUTE-SECRET"));
        assertFalse(journal.contains("TOKEN-SECRET"));
        assertTrue(journal.contains("\"attributeKeys\":[\"confirmToken\",\"zeta\"]"));
    }

    @Test
    void acceptedReplayConflictDeniedHandlerRejectionUnknownAndInvalidEachEmitExactlyOneEvent() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("audit.ok", OWNER, (context, command) ->
                new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 7L));
        registry.register("audit.reject", OWNER, (context, command) ->
                new CommandResult(command.id(), false, "RTS-UI-042", "rts.ui.test.reject",
                        Map.of("field", "value"), 0L));
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink, 42L);
        FixedIds ids = new FixedIds(100L);
        CommandId first = ids.next();

        CommandResult accepted = bus.execute(new RtsCommand(first, "audit.ok", Map.of("k", "1"),
                CommandOrigin.TEST, ACTOR));
        CommandResult replayed = bus.execute(new RtsCommand(first, "audit.ok", Map.of("k", "1"),
                CommandOrigin.TEST, ACTOR));
        CommandResult conflict = bus.execute(new RtsCommand(first, "audit.ok", Map.of("k", "2"),
                CommandOrigin.TEST, ACTOR));
        CommandResult denied = bus.execute(new RtsCommand(ids.next(), "audit.ok", Map.of(),
                CommandOrigin.AI_HTTP, "ai-client"));
        CommandResult handlerRejected = bus.execute(new RtsCommand(ids.next(), "audit.reject", Map.of(),
                CommandOrigin.TEST, ACTOR));
        CommandResult unknown = bus.execute(new RtsCommand(ids.next(), "audit.missing", Map.of(),
                CommandOrigin.TEST, ACTOR));
        CommandResult invalid = bus.execute(new RtsCommand(ids.next(), "audit.ok", Map.of("bad key!", "x"),
                CommandOrigin.TEST, ACTOR));

        assertTrue(accepted.accepted());
        assertEquals(accepted, replayed);
        assertEquals(CommandCodes.RTS_CORE_014, conflict.code());
        assertEquals(CommandCodes.RTS_CORE_015, denied.code());
        assertEquals("RTS-UI-042", handlerRejected.code());
        assertFalse(handlerRejected.accepted());
        assertEquals(CommandCodes.RTS_CORE_013, unknown.code());
        assertEquals(CommandCodes.MSG_UNKNOWN, unknown.messageKey());
        assertEquals(CommandCodes.MSG_INVALID_ARGS, invalid.messageKey());
        List<DiagnosticEvent> events = sink.events();
        assertEquals(7, events.size(), "exactly one audit event per execute call");
        String[] reasons = {CommandCodes.RTS_CMD_003, CommandCodes.RTS_CMD_003, CommandCodes.RTS_CORE_014,
                CommandCodes.RTS_CORE_015, "RTS-UI-042", CommandCodes.RTS_CORE_013, CommandCodes.RTS_CORE_013};
        String[] severities = {"INFO", "INFO", "WARN", "WARN", "ERROR", "WARN", "WARN"};
        String[] replays = {"false", "true", "false", "false", "false", "false", "false"};
        String[] acceptedFlags = {"true", "true", "false", "false", "false", "false", "false"};
        String[] modules = {OWNER.value(), OWNER.value(), OWNER.value(), OWNER.value(), OWNER.value(),
                "core", OWNER.value()};
        for (int i = 0; i < events.size(); i++) {
            DiagnosticEvent event = events.get(i);
            assertEquals(WHITELIST, event.fields().keySet());
            assertEquals(reasons[i], event.reasonCode(), "reason " + i);
            assertEquals(severities[i], event.severity().name(), "severity " + i);
            assertEquals(replays[i], event.fields().get("replay"), "replay " + i);
            assertEquals(acceptedFlags[i], event.fields().get("accepted"), "accepted " + i);
            assertEquals(modules[i], event.moduleId(), "module " + i);
            assertEquals(event.fields().get("command.id"), event.operationId());
            assertEquals(0L, event.seq());
            assertEquals("audit-session", event.sessionId());
        }
        assertEquals("7", events.get(0).fields().get("revision"));
        assertEquals("7", events.get(1).fields().get("revision"));
        assertEquals("0", events.get(2).fields().get("revision"));
        assertEquals("test", events.get(0).fields().get("actorType"));
        assertEquals("ai", events.get(3).fields().get("actorType"));
        assertEquals(7, log.appendCalls(), "accepted+replay+rejected combinations write the expected records");
    }

    @Test
    void throwingSinkNeverChangesTheResultAndDoesNotSuppressLaterEvents() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("audit.ok", OWNER, (context, command) ->
                new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of("ok", "yes"), 3L));
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink, 42L);
        CommandId id = new FixedIds(200L).next();
        sink.setAlwaysThrow(true);
        CommandResult first = bus.execute(new RtsCommand(id, "audit.ok", Map.of(), CommandOrigin.TEST, ACTOR));
        assertTrue(first.accepted());
        assertEquals(3L, first.revision());
        assertEquals(1, sink.events().size());
        assertEquals(2, log.appendCalls());

        sink.setAlwaysThrow(false);
        CommandResult replay = bus.execute(new RtsCommand(id, "audit.ok", Map.of(), CommandOrigin.TEST, ACTOR));
        assertEquals(first, replay);
        assertEquals(2, sink.events().size());
        assertEquals("true", sink.events().get(1).fields().get("replay"));
        assertEquals(CommandCodes.RTS_CMD_003, sink.events().get(1).reasonCode());
        assertEquals(2, log.appendCalls(), "replays never append records");
    }

    @Test
    void appendFailureIsAuditedAsError016AndTheSameIdCanRetryAfterRecovery() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("audit.ok", OWNER, (context, command) ->
                new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L));
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink, 42L);
        CommandId id = new FixedIds(300L).next();
        log.failNextAppend();

        CommandResult failed = bus.execute(new RtsCommand(id, "audit.ok", Map.of(), CommandOrigin.TEST, ACTOR));

        assertFalse(failed.accepted());
        assertEquals(CommandCodes.RTS_CORE_016, failed.code());
        assertEquals(CommandCodes.MSG_RECORD_FAILED, failed.messageKey());
        assertEquals(1, sink.events().size());
        DiagnosticEvent event = sink.events().get(0);
        assertEquals(WHITELIST, event.fields().keySet());
        assertEquals(CommandCodes.RTS_CORE_016, event.reasonCode());
        assertEquals("ERROR", event.severity().name());
        assertEquals("false", event.fields().get("accepted"));
        assertEquals("false", event.fields().get("replay"));
        assertEquals(CommandCodes.RTS_CORE_016, event.fields().get("code"));
        assertTrue(log.storedLines(SCOPE).isEmpty());

        CommandResult retried = bus.execute(new RtsCommand(id, "audit.ok", Map.of(), CommandOrigin.TEST, ACTOR));
        assertTrue(retried.accepted());
        assertEquals(2, sink.events().size());
        assertEquals("INFO", sink.events().get(1).severity().name());
        assertEquals(2, log.storedLines(SCOPE).size());
    }

    private static CommandBusImpl newBus(CommandRegistryImpl registry, InMemoryCommandLog log,
            RecordingSink sink, long tick) {
        return new CommandBusImpl(SCOPE, registry, log, sink, new MainThread() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void execute(Runnable task) {
                task.run();
            }
        }, new TickCounter(tick), new FixedClock(12345L), "audit-session");
    }
}
