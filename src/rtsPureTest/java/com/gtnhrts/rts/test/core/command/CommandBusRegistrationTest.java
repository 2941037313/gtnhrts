package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandHandler;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.command.LocalCommandAuthorizer;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.MainThreadViolation;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.test.core.command.testkit.FixedClock;
import com.gtnhrts.rts.test.core.command.testkit.FixedIds;
import com.gtnhrts.rts.test.core.command.testkit.InMemoryCommandLog;
import com.gtnhrts.rts.test.core.command.testkit.RecordingSink;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CommandBusRegistrationTest {

    private static final ScopeId SCOPE = ScopeId.solo("command-registration")
            .player(UUID.fromString("00000000-0000-0000-0000-000000000006"));
    private static final String ACTOR = "00000000-0000-0000-0000-0000000000bb";
    private static final ModuleId OWNER = new ModuleId("test-module");

    @Test
    void registryRejectsDuplicatesAndInvalidRegistrationsButPreservesTheFirst() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        CommandHandler first = (context, command) -> accepted(command);
        CommandHandler second = (context, command) -> accepted(command);
        assertTrue(registry.register("test.one", OWNER, first));
        List<Runnable> rejected = new ArrayList<>();
        rejected.add(() -> assertFalse(registry.register("test.one", OWNER, second)));
        rejected.add(() -> assertFalse(registry.register("test.one", new ModuleId("other"), second)));
        // Hyphenated segments are legal per the P015 compatibility adjudication (rts2.my-cmd2).
        for (String bad : new String[]{null, "", "nodot", "Upper.case", "a..b", "1a.b", "a.b c", "a.-b"}) {
            rejected.add(() -> assertFalse(registry.register(bad, OWNER, first)));
        }
        rejected.add(() -> assertFalse(registry.register("test.ownernull", null, first)));
        rejected.add(() -> assertFalse(registry.register("test.handlernull", OWNER, null)));
        for (Runnable check : rejected) {
            check.run();
        }

        assertEquals(Optional.of(first), registry.find("test.one").map(r -> r.handler()));
        assertEquals(OWNER, registry.find("test.one").orElseThrow().owner());
        assertEquals(List.of("test.one"), new ArrayList<>(registry.find("test.one").map(r -> List.of(r.name())).orElseThrow()));
        assertEquals(java.util.Set.of("test.one"), registry.names());
        assertTrue(registry.find(null).isEmpty());
        assertTrue(registry.find("missing.command").isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> registry.names().add("evil.command"));
        assertEquals(rejected.size(), sink.events().size());
        for (com.gtnhrts.rts.api.diag.DiagnosticEvent event : sink.events()) {
            assertEquals(CommandCodes.RTS_MOD_010, event.reasonCode());
            assertEquals("WARN", event.severity().name());
            assertEquals("module", event.sessionId());
        }
    }

    @Test
    void defaultAuthorizerAllowsLocalOriginsAndDeniesNetworkAndModuleOrigins() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("seen", context.origin().name()), 2L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = new CommandBusImpl(SCOPE, registry, log, sink, new MutableMainThread(), new TickCounter(10L),
                new FixedClock(1000L), "session-reg");
        FixedIds ids = new FixedIds(1L);
        for (CommandOrigin origin : new CommandOrigin[]{CommandOrigin.PLAYER_UI, CommandOrigin.HOTKEY,
                CommandOrigin.CHAT, CommandOrigin.RECOVERY, CommandOrigin.TEST}) {
            CommandResult result = bus.execute(new RtsCommand(ids.next(), "test.ok", Map.of(), origin, ACTOR));
            assertTrue(result.accepted(), origin.name());
            assertEquals(origin.name(), result.data().get("seen"));
        }
        for (CommandOrigin origin : new CommandOrigin[]{CommandOrigin.AI_HTTP, CommandOrigin.MODULE}) {
            CommandId id = ids.next();
            CommandResult result = bus.execute(new RtsCommand(id, "test.ok", Map.of(), origin, ACTOR));
            assertFalse(result.accepted(), origin.name());
            assertEquals(CommandCodes.RTS_CORE_015, result.code());
            assertEquals(CommandCodes.MSG_DENIED, result.messageKey());
            assertEquals(Optional.of(result), bus.lookup(id));
            assertEquals("WARN", sink.last().severity().name());
            assertEquals(CommandCodes.RTS_CORE_015, sink.last().reasonCode());
        }
        assertEquals(5, calls.get());
        assertEquals(12, log.appendCalls(), "accepted commands have BEGIN+RESULT, denials RESULT-only");
        for (com.gtnhrts.rts.api.diag.DiagnosticEvent event : sink.events()) {
            assertEquals(OWNER.value(), event.moduleId());
            assertEquals(event.fields().get("command.id"), event.operationId());
            assertEquals(1000L, event.atMs());
        }
        assertEquals("session-reg", sink.events().get(0).sessionId());
        assertEquals("2", sink.events().get(0).fields().get("revision"));
    }

    @Test
    void customAuthorizerCanReplaceTheDefaultOnlyOnce() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("test.ok", OWNER, (context, command) -> accepted(command));
        CommandBusImpl bus = new CommandBusImpl(SCOPE, registry, new InMemoryCommandLog(), sink,
                new MutableMainThread(), new TickCounter(1L), new FixedClock(1L), "session");
        bus.setAuthorizer((command, context) -> command.origin() == CommandOrigin.AI_HTTP);
        FixedIds ids = new FixedIds(10L);

        CommandResult allowed = bus.execute(new RtsCommand(ids.next(), "test.ok", Map.of(),
                CommandOrigin.AI_HTTP, "ai-agent"));
        CommandResult denied = bus.execute(new RtsCommand(ids.next(), "test.ok", Map.of(),
                CommandOrigin.MODULE, "some-module"));
        assertTrue(allowed.accepted());
        assertEquals(CommandCodes.RTS_CORE_015, denied.code());
        assertThrows(IllegalStateException.class,
                () -> bus.setAuthorizer((command, context) -> true));
        assertThrows(NullPointerException.class, () -> bus.setAuthorizer(null));
    }

    @Test
    void unknownCommandsAndMalformedArgumentsAreRejectedWith013AndRecorded() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return accepted(command);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = new CommandBusImpl(SCOPE, registry, log, sink, new MutableMainThread(), new TickCounter(3L),
                new FixedClock(5L), "session");
        FixedIds ids = new FixedIds(20L);
        CommandId unknownId = ids.next();
        CommandResult unknown = bus.execute(new RtsCommand(unknownId, "test.missing", Map.of(),
                CommandOrigin.TEST, ACTOR));
        assertEquals(CommandCodes.RTS_CORE_013, unknown.code());
        assertEquals(CommandCodes.MSG_UNKNOWN, unknown.messageKey());
        assertFalse(unknown.accepted());
        assertEquals(Optional.of(unknown), bus.lookup(unknownId));
        assertEquals(unknown, bus.execute(new RtsCommand(unknownId, "test.missing", Map.of(),
                CommandOrigin.TEST, ACTOR)));

        String tooLongValue = "x".repeat(1025);
        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int i = 0; i < 33; i++) {
            tooMany.put("k" + i, "v");
        }
        List<Map<String, String>> invalidArgs = List.of(
                Map.of("bad key!", "v"),
                Map.of("valid", tooLongValue),
                tooMany,
                Map.of("k".repeat(65), "v"));
        for (Map<String, String> args : invalidArgs) {
            CommandResult invalid = bus.execute(new RtsCommand(ids.next(), "test.ok", args,
                    CommandOrigin.TEST, ACTOR));
            assertFalse(invalid.accepted());
            assertEquals(CommandCodes.RTS_CORE_013, invalid.code());
            assertEquals(CommandCodes.MSG_INVALID_ARGS, invalid.messageKey());
        }
        assertEquals(0, calls.get());
        assertEquals(5, log.appendCalls(), "one RESULT-only line per new rejected request; replay adds none");
        for (String line : log.storedLines(SCOPE)) {
            assertFalse(line.contains(tooLongValue));
            assertFalse(line.contains("\"phase\":\"BEGIN\""));
            assertTrue(line.contains("\"phase\":\"RESULT\""));
        }
        assertEquals("WARN", sink.last().severity().name());
        assertEquals(CommandCodes.RTS_CORE_013, sink.last().reasonCode());
    }

    @Test
    void nonMainThreadExecutionThrowsRun001WithoutSideEffects() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return accepted(command);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        MutableMainThread main = new MutableMainThread();
        main.main = false;
        CommandBus bus = new CommandBusImpl(SCOPE, registry, log, sink, main, new TickCounter(0L),
                new FixedClock(0L), "session");
        CommandId id = new FixedIds(30L).next();
        MainThreadViolation violation = assertThrows(MainThreadViolation.class,
                () -> bus.execute(new RtsCommand(id, "test.ok", Map.of(), CommandOrigin.TEST, ACTOR)));
        assertEquals(CommandCodes.RTS_RUN_001, violation.code());
        assertThrows(MainThreadViolation.class, () -> bus.lookup(id));
        assertEquals(0, calls.get());
        assertEquals(0, log.appendCalls());
        assertTrue(sink.events().isEmpty());
        main.main = true;
        assertTrue(bus.execute(new RtsCommand(id, "test.ok", Map.of(), CommandOrigin.TEST, ACTOR)).accepted());
        assertEquals(1, calls.get());
        assertEquals(2, log.appendCalls());
        assertEquals(1, sink.events().size());
    }

    @Test
    void handlerReentryThrowsIllegalStateAndNeverWritesTheNestedBegin() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = new CommandBusImpl(SCOPE, registry, log, sink, new MutableMainThread(), new TickCounter(9L),
                new FixedClock(1L), "session");
        AtomicReference<IllegalStateException> observed = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        FixedIds ids = new FixedIds(40L);
        CommandId outer = ids.next();
        CommandId inner = ids.next();
        registry.register("test.reenter", OWNER, (context, command) -> {
            calls.incrementAndGet();
            try {
                bus.execute(new RtsCommand(inner, "test.reenter", Map.of(), CommandOrigin.TEST, ACTOR));
            } catch (IllegalStateException expected) {
                observed.set(expected);
            }
            return accepted(command);
        });

        CommandResult result = bus.execute(new RtsCommand(outer, "test.reenter", Map.of(),
                CommandOrigin.TEST, ACTOR));

        assertTrue(result.accepted());
        assertNotNull(observed.get());
        assertEquals(1, calls.get());
        assertEquals(2, log.appendCalls(), "only outer BEGIN+RESULT are written");
        assertEquals(2, log.storedLines(SCOPE).size());
        assertTrue(log.storedLines(SCOPE).stream().noneMatch(line -> line.contains(inner.canonical())));
        assertTrue(bus.lookup(inner).isEmpty());
        assertEquals(1, sink.events().size());
        assertEquals(outer.canonical(), sink.events().get(0).fields().get("command.id"));
        assertEquals(11, sink.events().get(0).fields().size());
    }

    private static CommandResult accepted(RtsCommand command) {
        return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L);
    }

    private static final class MutableMainThread implements MainThread {
        private boolean main = true;

        @Override
        public boolean isMainThread() {
            return main;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }
    }
}
