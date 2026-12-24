package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.test.core.command.testkit.FixedClock;
import com.gtnhrts.rts.test.core.command.testkit.FixedIds;
import com.gtnhrts.rts.test.core.command.testkit.InMemoryCommandLog;
import com.gtnhrts.rts.test.core.command.testkit.RecordingSink;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CommandIdempotencyTest {

    private static final ScopeId SCOPE = ScopeId.solo("command-idempotency")
            .player(UUID.fromString("00000000-0000-0000-0000-000000000005"));
    private static final String ACTOR = "00000000-0000-0000-0000-0000000000aa";
    private static final ModuleId OWNER = new ModuleId("test-module");

    @Test
    void sameIdSameArgsExecutesOnceAndReplaysAcrossReopen() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.echo", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("result", "public-result"), 7L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = newBus(registry, log, sink, new TickCounter(42L));
        CommandId id = FixedIdsSeed.ONE.next();
        RtsCommand command = new RtsCommand(id, "test.echo", Map.of("a", "secret-arg-value"),
                CommandOrigin.CHAT, ACTOR);

        CommandResult first = bus.execute(command);
        CommandResult second = bus.execute(command);

        assertTrue(first.accepted());
        assertEquals("", first.code());
        assertEquals("public-result", first.data().get("result"));
        assertEquals(7L, first.revision());
        assertEquals(first, second);
        assertEquals(1, calls.get());
        assertEquals(2, log.appendCalls());
        assertEquals(2, sink.events().size());
        assertFalse(Boolean.parseBoolean(sink.events().get(0).fields().get("replay")));
        assertTrue(Boolean.parseBoolean(sink.events().get(1).fields().get("replay")));
        assertEquals(CommandCodes.RTS_CMD_003, sink.events().get(1).reasonCode());
        String stored = String.join("\n", log.storedLines(SCOPE));
        assertFalse(stored.contains("secret-arg-value"), "raw argument value must not be persisted");

        RecordingSink reopenedSink = new RecordingSink();
        CommandBus reopened = newBus(registry, log, reopenedSink, new TickCounter(99L));
        assertEquals(Optional.of(first), reopened.lookup(id));
        CommandResult replayed = reopened.execute(command);
        assertEquals(first, replayed);
        assertEquals(1, calls.get());
        assertEquals(2, log.appendCalls());
        assertEquals(1, reopenedSink.events().size());
        assertTrue(Boolean.parseBoolean(reopenedSink.events().get(0).fields().get("replay")));
        assertEquals("7", sink.events().get(0).fields().get("revision"));
    }

    @Test
    void sameIdDifferentArgumentsOrNameConflictsWith014AndKeepsFirstResult() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.echo", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("value", command.args().get("value")), 1L);
        });
        registry.register("test.other", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = newBus(registry, log, sink, new TickCounter(5L));
        CommandId id = FixedIdsSeed.ONE.next();
        CommandResult original = bus.execute(new RtsCommand(id, "test.echo", Map.of("value", "one"),
                CommandOrigin.CHAT, ACTOR));

        CommandResult changedArgs = bus.execute(new RtsCommand(id, "test.echo",
                Map.of("value", "two"), CommandOrigin.CHAT, ACTOR));
        CommandResult changedName = bus.execute(new RtsCommand(id, "test.other", Map.of("value", "one"),
                CommandOrigin.CHAT, ACTOR));
        CommandResult retried = bus.execute(new RtsCommand(id, "test.echo", Map.of("value", "one"),
                CommandOrigin.CHAT, ACTOR));

        assertTrue(original.accepted());
        assertEquals(CommandCodes.RTS_CORE_014, changedArgs.code());
        assertEquals(CommandCodes.MSG_CONFLICT, changedArgs.messageKey());
        assertEquals(CommandCodes.RTS_CORE_014, changedName.code());
        assertFalse(changedArgs.accepted());
        assertEquals(1, calls.get());
        assertEquals(original, retried);
        assertEquals(original, bus.lookup(id).orElseThrow());
        assertEquals(2, log.appendCalls(), "conflicts must not append records");
        assertEquals(4, sink.events().size());
        assertEquals(CommandCodes.RTS_CORE_014, sink.events().get(1).reasonCode());
        assertEquals("WARN", sink.events().get(1).severity().name());
        assertEquals("false", sink.events().get(1).fields().get("replay"));
        assertEquals("true", sink.events().get(3).fields().get("replay"));
    }

    @Test
    void sameIdAcrossActorOrOriginIsDeniedWith015AndNeverLeaksTheOldResult() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.echo", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("private", "first-actor-only"), 3L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = newBus(registry, log, sink, new TickCounter(8L));
        CommandId id = FixedIdsSeed.ONE.next();
        CommandResult original = bus.execute(new RtsCommand(id, "test.echo", Map.of("k", "v"),
                CommandOrigin.CHAT, ACTOR));

        CommandResult otherActor = bus.execute(new RtsCommand(id, "test.echo", Map.of("k", "v"),
                CommandOrigin.CHAT, "intruder-actor"));
        CommandResult otherOrigin = bus.execute(new RtsCommand(id, "test.echo", Map.of("k", "v"),
                CommandOrigin.PLAYER_UI, ACTOR));
        CommandResult originalAgain = bus.execute(new RtsCommand(id, "test.echo", Map.of("k", "v"),
                CommandOrigin.CHAT, ACTOR));

        assertTrue(original.accepted());
        assertEquals(CommandCodes.RTS_CORE_015, otherActor.code());
        assertEquals(CommandCodes.MSG_DENIED, otherActor.messageKey());
        assertTrue(otherActor.data().isEmpty(), "denial must not reveal the recorded result data");
        assertNotEquals(original, otherActor);
        assertEquals(CommandCodes.RTS_CORE_015, otherOrigin.code());
        assertTrue(otherOrigin.data().isEmpty());
        assertEquals(original, originalAgain);
        assertEquals(1, calls.get(), "denied retries never invoke the handler");
        assertEquals(2, log.appendCalls(), "cross-actor/origin denials are not appended");
        assertEquals(original, bus.lookup(id).orElseThrow());
        assertEquals(4, sink.events().size());
        assertEquals("WARN", sink.events().get(1).severity().name());
        assertEquals(CommandCodes.RTS_CORE_015, sink.events().get(1).reasonCode());
    }

    @Test
    void differentCommandIdsAreIndependentAndUnknownLookupIsEmpty() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("test.counter", OWNER, (context, command) -> {
            int n = calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("n", Integer.toString(n)), n);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = newBus(registry, log, sink, new TickCounter(0L));
        FixedIds ids = new FixedIds(1L);
        CommandResult first = bus.execute(new RtsCommand(ids.next(), "test.counter", Map.of(),
                CommandOrigin.TEST, ACTOR));
        CommandResult second = bus.execute(new RtsCommand(ids.next(), "test.counter", Map.of(),
                CommandOrigin.TEST, ACTOR));

        assertEquals("1", first.data().get("n"));
        assertEquals("2", second.data().get("n"));
        assertEquals(2, calls.get());
        assertEquals(4, log.appendCalls());
        assertTrue(bus.lookup(new CommandId(UUID.randomUUID())).isEmpty());
        assertFalse(first.equals(second));
    }

    @Test
    void handlerExceptionAndInvalidReturnBecomeCached001Failures() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger throwingCalls = new AtomicInteger();
        registry.register("test.throw", OWNER, (context, command) -> {
            throwingCalls.incrementAndGet();
            throw new IllegalStateException("sensitive failure text");
        });
        AtomicInteger nullCalls = new AtomicInteger();
        registry.register("test.null", OWNER, (context, command) -> {
            nullCalls.incrementAndGet();
            return null;
        });
        AtomicInteger wrongIdCalls = new AtomicInteger();
        registry.register("test.wrongid", OWNER, (context, command) -> {
            wrongIdCalls.incrementAndGet();
            return new CommandResult(new CommandId(UUID.randomUUID()), true, "", CommandCodes.MSG_OK,
                    Map.of(), 0L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBus bus = newBus(registry, log, sink, new TickCounter(1L));
        CommandId throwId = FixedIdsSeed.ONE.next();
        CommandId nullId = FixedIdsSeed.ONE.next();
        CommandId wrongId = FixedIdsSeed.ONE.next();

        CommandResult thrown = bus.execute(new RtsCommand(throwId, "test.throw", Map.of(), CommandOrigin.TEST, ACTOR));
        CommandResult thrownReplay = bus.execute(new RtsCommand(throwId, "test.throw", Map.of(), CommandOrigin.TEST, ACTOR));
        CommandResult returnedNull = bus.execute(new RtsCommand(nullId, "test.null", Map.of(), CommandOrigin.TEST, ACTOR));
        CommandResult returnedNullAgain = bus.execute(new RtsCommand(nullId, "test.null", Map.of(), CommandOrigin.TEST, ACTOR));
        CommandResult wrong = bus.execute(new RtsCommand(wrongId, "test.wrongid", Map.of(), CommandOrigin.TEST, ACTOR));

        for (CommandResult result : new CommandResult[]{thrown, returnedNull, wrong}) {
            assertFalse(result.accepted());
            assertEquals(CommandCodes.RTS_CMD_001, result.code());
            assertEquals(CommandCodes.MSG_FAILED, result.messageKey());
            assertTrue(result.data().isEmpty());
            assertEquals(0L, result.revision());
        }
        assertEquals(thrown, thrownReplay);
        assertEquals(returnedNull, returnedNullAgain);
        assertEquals(1, throwingCalls.get());
        assertEquals(1, nullCalls.get());
        assertEquals(1, wrongIdCalls.get());
        assertEquals(Optional.of(thrown), bus.lookup(throwId));
        assertEquals(Optional.of(returnedNull), bus.lookup(nullId));
        assertEquals(6, log.appendCalls(), "each failure is a durable BEGIN+RESULT pair");
        for (int i = 0; i < 5; i++) {
            assertEquals("ERROR", sink.events().get(i).severity().name());
            assertEquals(CommandCodes.RTS_CMD_001, sink.events().get(i).reasonCode());
        }
        assertFalse(sink.events().get(0).fields().toString().contains("sensitive failure text"));
    }

    private static CommandBusImpl newBus(CommandRegistryImpl registry, InMemoryCommandLog log,
            RecordingSink sink, TickCounter ticker) {
        return new CommandBusImpl(SCOPE, registry, log, sink, ALWAYS_MAIN, ticker,
                new FixedClock(123456L), "command-test");
    }

    private static final MainThread ALWAYS_MAIN = new MainThread() {
        @Override
        public boolean isMainThread() {
            return true;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }
    };

    private static final class FixedIdsSeed {
        static final FixedIds ONE = new FixedIds(100L);
    }
}
