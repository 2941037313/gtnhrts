package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandRecords;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.command.JournalCommandLog;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.test.core.command.testkit.FixedClock;
import com.gtnhrts.rts.test.core.command.testkit.FixedIds;
import com.gtnhrts.rts.test.core.command.testkit.InMemoryCommandLog;
import com.gtnhrts.rts.test.core.command.testkit.RecordingSink;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CommandRecoveryTest {

    private static final ScopeId SCOPE = ScopeId.solo("command-recovery")
            .player(UUID.fromString("00000000-0000-0000-0000-000000000008"));
    private static final String ACTOR = "00000000-0000-0000-0000-0000000000dd";
    private static final ModuleId OWNER = new ModuleId("recovery-owner");

    @Test
    void beginAppendFailureDoesNotExecuteAndSameIdCanRetrySuccessfully() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("recovery.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("n", Integer.toString(calls.get())), 4L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink);
        CommandId id = new FixedIds(1L).next();
        RtsCommand command = new RtsCommand(id, "recovery.ok", Map.of("k", "v"), CommandOrigin.TEST, ACTOR);
        log.failNextAppend();

        CommandResult failed = bus.execute(command);

        assertFalse(failed.accepted());
        assertEquals(CommandCodes.RTS_CORE_016, failed.code());
        assertEquals(CommandCodes.MSG_RECORD_FAILED, failed.messageKey());
        assertEquals(0, calls.get(), "no handler runs without a durable BEGIN");
        assertEquals(1, log.appendCalls());
        assertTrue(log.storedLines(SCOPE).isEmpty());
        assertTrue(bus.lookup(id).isEmpty());
        assertEquals(1, sink.events().size());
        assertEquals(CommandCodes.RTS_CORE_016, sink.events().get(0).reasonCode());
        assertEquals("ERROR", sink.events().get(0).severity().name());
        assertEquals("false", sink.events().get(0).fields().get("replay"));

        CommandResult retried = bus.execute(command);
        assertTrue(retried.accepted());
        assertEquals("1", retried.data().get("n"));
        assertEquals(1, calls.get());
        assertEquals(2, log.storedLines(SCOPE).size());
        assertEquals(Optional.of(retried), bus.lookup(id));
        assertEquals(2, sink.events().size());
        assertEquals("INFO", sink.events().get(1).severity().name());
    }

    @Test
    void resultAppendFailureReturnsUnknownOutcomeAndNeverReplaysTheExecutedHandler() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("recovery.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                    Map.of("sideEffect", "already-happened"), 9L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink);
        CommandId id = new FixedIds(10L).next();
        RtsCommand command = new RtsCommand(id, "recovery.ok", Map.of("k", "v"), CommandOrigin.TEST, ACTOR);
        log.failAppendAt(2);

        CommandResult first = bus.execute(command);
        CommandResult unknownLookup = bus.lookup(id).orElseThrow();
        CommandResult retry = bus.execute(command);

        assertFalse(first.accepted());
        assertEquals(CommandCodes.RTS_CORE_016, first.code());
        assertEquals(CommandCodes.MSG_UNKNOWN_OUTCOME, first.messageKey());
        assertTrue(first.data().isEmpty(), "handler result must not be cached or exposed as success");
        assertEquals(CommandCodes.RTS_CORE_016, unknownLookup.code());
        assertEquals(CommandCodes.MSG_UNKNOWN_OUTCOME, unknownLookup.messageKey());
        assertEquals(first, unknownLookup);
        assertEquals(first, retry);
        assertEquals(1, calls.get(), "retry after unknown outcome must not re-execute");
        assertEquals(2, log.appendCalls(), "retry appends nothing");
        assertEquals(1, log.storedLines(SCOPE).size());
        assertTrue(log.storedLines(SCOPE).get(0).contains("\"phase\":\"BEGIN\""));
        assertEquals(2, sink.events().size());
        assertEquals("false", sink.events().get(0).fields().get("replay"));
        assertEquals("true", sink.events().get(1).fields().get("replay"));
        for (DiagnosticEvent event : sink.events()) {
            assertEquals(CommandCodes.RTS_CORE_016, event.reasonCode());
            assertEquals("ERROR", event.severity().name());
        }

        RecordingSink reopenedSink = new RecordingSink();
        CommandBusImpl reopened = newBus(registry, log, reopenedSink);
        assertEquals(CommandCodes.RTS_CORE_016, reopened.lookup(id).orElseThrow().code());
        assertTrue(reopenedSink.events().isEmpty(), "an open BEGIN is not a blocked replay");
        assertEquals(first, reopened.execute(command));
        assertEquals(1, calls.get());
        assertEquals(2, log.appendCalls());
        assertEquals(1, reopenedSink.events().size());
        assertEquals("true", reopenedSink.events().get(0).fields().get("replay"));
    }

    @Test
    void beginOnlyRecordLookupReturnsSyntheticUnknownOutcomeAndRejectsRetryWithoutWriting() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("recovery.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandId id = new FixedIds(20L).next();
        RtsCommand command = new RtsCommand(id, "recovery.ok", Map.of("k", "v"), CommandOrigin.CHAT, ACTOR);
        log.append(SCOPE, CommandRecords.beginLine(command, 17L, List.of("dryRun")));

        CommandBusImpl bus = newBus(registry, log, sink);

        Optional<CommandResult> found = bus.lookup(id);
        assertTrue(found.isPresent());
        assertFalse(found.get().accepted());
        assertEquals(CommandCodes.RTS_CORE_016, found.get().code());
        assertEquals(CommandCodes.MSG_UNKNOWN_OUTCOME, found.get().messageKey());
        CommandResult retry = bus.execute(command);
        assertEquals(found.get(), retry);
        assertEquals(0, calls.get());
        assertEquals(1, log.appendCalls());
        assertEquals(1, log.storedLines(SCOPE).size());
        assertEquals(1, sink.events().size());
        assertEquals(CommandCodes.RTS_CORE_016, sink.events().get(0).reasonCode());
        assertEquals("ERROR", sink.events().get(0).severity().name());
        assertEquals("true", sink.events().get(0).fields().get("replay"));
        assertEquals("dryRun", sink.events().get(0).fields().get("attributeKeys"));
    }

    @Test
    void malformedOrConflictingCommandRecordsBlockTheBusWithoutRewritingTheLog() {
        CommandId id = new FixedIds(30L).next();
        RtsCommand acceptedCommand = new RtsCommand(id, "recovery.ok", Map.of("k", "v"),
                CommandOrigin.CHAT, ACTOR);
        RtsCommand differentCommand = new RtsCommand(id, "recovery.ok", Map.of("k", "changed"),
                CommandOrigin.CHAT, ACTOR);
        CommandResult accepted = new CommandResult(id, true, "", CommandCodes.MSG_OK, Map.of(), 1L);
        String begin = CommandRecords.beginLine(acceptedCommand, 5L, List.of());
        String acceptedResult = CommandRecords.resultLine(acceptedCommand, 5L, List.of(), accepted);
        String mismatchedResult = CommandRecords.resultLine(differentCommand, 5L, List.of(), accepted);

        assertBlocked(id, List.of("{not-json"));
        assertBlocked(id, List.of(begin.replace("\"BEGIN\"", "\"WEIRD\"")));
        assertBlocked(id, List.of(acceptedResult));
        assertBlocked(id, List.of(begin, begin));
        assertBlocked(id, List.of(begin, acceptedResult, acceptedResult));
        assertBlocked(id, List.of(begin, mismatchedResult));
        assertBlocked(id, List.of(begin.replace("\"v\":1", "\"v\":2")));
        assertBlocked(id, List.of(begin.replace("\"argsDigest\":\"sha256:", "\"argsDigest\":\"sha256:XYZ")));
    }

    @Test
    void replayFailureBlocksTheBusAndEmitsExactlyOneError() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("recovery.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        log.setFailReplay(true);

        CommandBusImpl bus = newBus(registry, log, sink);

        assertEquals(1, sink.events().size());
        assertEquals(CommandCodes.RTS_CORE_016, sink.events().get(0).reasonCode());
        assertEquals("ERROR", sink.events().get(0).severity().name());
        assertEquals("command.replay", sink.events().get(0).operationId());
        CommandId id = new FixedIds(40L).next();
        CommandResult result = bus.execute(new RtsCommand(id, "recovery.ok", Map.of(), CommandOrigin.TEST, ACTOR));
        assertFalse(result.accepted());
        assertEquals(CommandCodes.RTS_CORE_016, result.code());
        assertEquals(CommandCodes.MSG_RECORD_UNREADABLE, result.messageKey());
        assertEquals(0, calls.get());
        assertEquals(0, log.appendCalls());
        assertTrue(bus.lookup(id).isEmpty());
        assertEquals(2, sink.events().size());
    }

    @Test
    void foreignJournalRecordsAreIgnoredWithoutBlockingOrRewriting() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        registry.register("recovery.ok", OWNER, (context, command) ->
                new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L));
        InMemoryCommandLog log = new InMemoryCommandLog();
        List<String> foreign = List.of(
                "{\"record\":\"ledger\",\"v\":1,\"amount\":\"5\"}",
                "{\"record\":\"instruction\",\"phase\":\"BEGIN\"}",
                "{\"owner\":\"other\"}");
        for (String line : foreign) {
            log.append(SCOPE, line);
        }

        CommandBusImpl bus = newBus(registry, log, sink);

        assertTrue(sink.events().isEmpty());
        CommandId id = new FixedIds(50L).next();
        CommandResult result = bus.execute(new RtsCommand(id, "recovery.ok", Map.of(), CommandOrigin.TEST, ACTOR));
        assertTrue(result.accepted());
        assertEquals(Optional.of(result), bus.lookup(id));
        List<String> stored = log.storedLines(SCOPE);
        assertEquals(5, stored.size());
        assertEquals(foreign, stored.subList(0, 3), "foreign records are untouched and in order");
    }

    @Test
    void journalCommandLogPassesLinesThroughToTheSharedIntentStream() {
        FakeJournal journal = new FakeJournal();
        JournalCommandLog log = new JournalCommandLog(journal);
        log.append(SCOPE, "{\"record\":\"command\",\"phase\":\"BEGIN\"}");
        log.append(SCOPE, "{\"record\":\"other\",\"x\":\"1\"}");
        assertEquals(List.of("{\"record\":\"command\",\"phase\":\"BEGIN\"}", "{\"record\":\"other\",\"x\":\"1\"}"),
                log.replay(SCOPE));
        assertEquals(2, journal.appended);
    }

    private static void assertBlocked(CommandId id, List<String> seed) {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        AtomicInteger calls = new AtomicInteger();
        registry.register("recovery.ok", OWNER, (context, command) -> {
            calls.incrementAndGet();
            return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK, Map.of(), 1L);
        });
        InMemoryCommandLog log = new InMemoryCommandLog();
        for (String line : seed) {
            log.append(SCOPE, line);
        }
        int seededAppends = log.appendCalls();
        List<String> before = log.storedLines(SCOPE);

        CommandBusImpl bus = newBus(registry, log, sink);

        assertEquals(1, sink.events().size(), "one replay ERROR for " + seed);
        DiagnosticEvent replayError = sink.events().get(0);
        assertEquals(CommandCodes.RTS_CORE_016, replayError.reasonCode());
        assertEquals("ERROR", replayError.severity().name());
        assertEquals("core", replayError.moduleId());
        assertEquals("command.replay", replayError.operationId());
        assertTrue(bus.lookup(id).isEmpty(), "blocked bus has no lookup results");
        CommandId attemptId = new FixedIds(900L).next();
        CommandResult result = bus.execute(new RtsCommand(attemptId, "recovery.ok", Map.of(),
                CommandOrigin.TEST, ACTOR));
        assertFalse(result.accepted());
        assertEquals(CommandCodes.RTS_CORE_016, result.code());
        assertEquals(CommandCodes.MSG_RECORD_UNREADABLE, result.messageKey());
        assertEquals(0, calls.get());
        assertEquals(seededAppends, log.appendCalls(), "blocked execute never appends");
        assertEquals(before, log.storedLines(SCOPE), "the journal is never truncated or rewritten");
        assertEquals(2, sink.events().size());
        assertEquals(CommandCodes.RTS_CORE_016, sink.events().get(1).reasonCode());
        assertEquals("ERROR", sink.events().get(1).severity().name());
    }

    private static CommandBusImpl newBus(CommandRegistryImpl registry, InMemoryCommandLog log,
            RecordingSink sink) {
        return new CommandBusImpl(SCOPE, registry, log, sink, new MainThread() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void execute(Runnable task) {
                task.run();
            }
        }, new TickCounter(7L), new FixedClock(100L), "recovery-session");
    }

    private static final class FakeJournal implements Journal {

        private final List<String> lines = new ArrayList<>();
        private int appended;

        @Override
        public void appendIntent(ScopeId scope, String jsonLine) {
            appended++;
            lines.add(jsonLine);
        }

        @Override
        public List<String> replayIntents(ScopeId scope) {
            return List.copyOf(lines);
        }

        @Override
        public void begin(ScopeId scope, String changeSetId, List<DataKey> keys,
                Map<DataKey, String> expected) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void put(ScopeId scope, String changeSetId, DataKey key, String newChecksum,
                Path stagedFile) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void commit(ScopeId scope, String changeSetId, int count, String digest) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean applied(ScopeId scope, String changeSetId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> unapplied(ScopeId scope) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void prune(ScopeId scope, int keep) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void truncateIntents(ScopeId scope, long keepFromIndex) {
            throw new UnsupportedOperationException();
        }
    }
}
