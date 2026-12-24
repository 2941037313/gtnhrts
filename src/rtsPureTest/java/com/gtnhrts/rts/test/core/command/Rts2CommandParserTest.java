package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.core.command.BuiltinRts2Commands;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.command.Rts2CommandParser;
import com.gtnhrts.rts.core.command.Rts2Request;
import com.gtnhrts.rts.core.command.StatusSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.test.core.command.testkit.FakePlayerControl;
import com.gtnhrts.rts.test.core.command.testkit.FakeStatusSource;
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
import org.junit.jupiter.api.Test;

class Rts2CommandParserTest {

    private static final ScopeId SCOPE = ScopeId.solo("rts2-parser")
            .player(UUID.fromString("00000000-0000-0000-0000-000000000009"));
    private static final String ACTOR = "00000000-0000-0000-0000-0000000000ee";
    private static final String VERSION = "0.2.0.0";

    @Test
    void parserAcceptsSubcommandsAndBoundedKeyValueOptions() {
        Rts2Request status = Rts2CommandParser.parse(new String[]{"status"}).orElseThrow();
        assertEquals("rts2.status", status.name());
        assertTrue(status.args().isEmpty());

        String key32 = "a".repeat(32);
        String value256 = "v".repeat(256);
        Rts2Request echo = Rts2CommandParser.parse(new String[]{"my-cmd2", "Key_1=a=b", "flag=x y",
                key32 + "=" + value256}).orElseThrow();
        assertEquals("rts2.my-cmd2", echo.name());
        assertEquals("a=b", echo.args().get("Key_1"));
        assertEquals("x y", echo.args().get("flag"));
        assertEquals(value256, echo.args().get(key32));
        assertEquals(3, echo.args().size());

        String[] maxOptions = new String[17];
        maxOptions[0] = "status";
        for (int i = 0; i < 16; i++) {
            maxOptions[i + 1] = "k" + i + "=v" + i;
        }
        Optional<Rts2Request> many = Rts2CommandParser.parse(maxOptions);
        assertTrue(many.isPresent());
        assertEquals(16, many.get().args().size());
        assertEquals("v0", many.get().args().get("k0"));
        assertTrue(echo.args().keySet().contains("Key_1"));
        assertThrowsUnsupported(() -> echo.args().put("x", "y"));
    }

    @Test
    void parserRejectsMissingMalformedDuplicateAndTooManyTokens() {
        List<String[]> invalid = new ArrayList<>();
        invalid.add(null);
        invalid.add(new String[0]);
        invalid.add(new String[]{null});
        invalid.add(new String[]{""});
        invalid.add(new String[]{"Status"});
        invalid.add(new String[]{"my_cmd"});
        invalid.add(new String[]{"-bad"});
        invalid.add(new String[]{"a".repeat(33)});
        invalid.add(new String[]{"status", "not-an-option"});
        invalid.add(new String[]{"status", "=value"});
        invalid.add(new String[]{"status", "key="});
        invalid.add(new String[]{"status", "bad key=value"});
        invalid.add(new String[]{"status", "key=value", "key=again"});
        invalid.add(new String[]{"status", "k".repeat(33) + "=value"});
        invalid.add(new String[]{"status", "key=" + "v".repeat(257)});
        invalid.add(new String[]{"status", "key=line\nbreak"});
        invalid.add(new String[]{"status", "key=tab\tbreak"});
        invalid.add(new String[]{"status", "key=ok", null});
        String[] tooMany = new String[18];
        tooMany[0] = "status";
        for (int i = 0; i < 17; i++) {
            tooMany[i + 1] = "k" + i + "=v";
        }
        invalid.add(tooMany);
        for (String[] args : invalid) {
            assertTrue(Rts2CommandParser.parse(args).isEmpty(), "should reject " + java.util.Arrays.toString(args));
        }
    }

    @Test
    void builtinStatusReadsLiveRowsOnEveryCallAndFormatsSortedModules() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        FakeStatusSource source = new FakeStatusSource(
                new StatusSource.StatusRow("zeta", "2.0", ModuleState.ENABLED, null),
                new StatusSource.StatusRow("alpha", "1.0", ModuleState.UNAVAILABLE, "RTS-MOD-003"),
                new StatusSource.StatusRow("mid", "1.5", ModuleState.DISABLED, ""));
        FakePlayerControl player = new FakePlayerControl();
        FakeServices services = new FakeServices().with(PlayerControl.class, player);
        BuiltinRts2Commands.register(registry, source, services, VERSION);
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = newBus(registry, log, sink, 42L);
        FixedIds ids = new FixedIds(1L);

        CommandResult first = bus.execute(new RtsCommand(ids.next(), "rts2.status", Map.of(),
                CommandOrigin.CHAT, ACTOR));

        assertTrue(first.accepted());
        assertEquals("", first.code());
        assertEquals(CommandCodes.MSG_STATUS_OK, first.messageKey());
        assertEquals(0L, first.revision());
        assertEquals(VERSION, first.data().get("version"));
        assertEquals("alpha@1.0=UNAVAILABLE(RTS-MOD-003);mid@1.5=DISABLED;zeta@2.0=ENABLED",
                first.data().get("modules"));
        assertEquals("AUTO", first.data().get("player.owner"));
        assertEquals("NONE", first.data().get("player.reason"));
        assertEquals(1, source.reads());

        source.setRows(List.of(new StatusSource.StatusRow("only", "9.9", ModuleState.FAILED, "RTS-MOD-007")));
        player.requestPause(com.gtnhrts.rts.api.nav.PlayerControl.Reason.USER_PAUSE, 50L);
        CommandResult second = bus.execute(new RtsCommand(ids.next(), "rts2.status", Map.of(),
                CommandOrigin.PLAYER_UI, ACTOR));
        assertEquals("only@9.9=FAILED(RTS-MOD-007)", second.data().get("modules"));
        assertEquals("PAUSED", second.data().get("player.owner"));
        assertEquals("USER_PAUSE", second.data().get("player.reason"));
        assertEquals(2, source.reads(), "status is never cached");

        CommandResult badArgs = bus.execute(new RtsCommand(ids.next(), "rts2.status", Map.of("x", "1"),
                CommandOrigin.CHAT, ACTOR));
        assertFalse(badArgs.accepted());
        assertEquals(CommandCodes.RTS_CORE_013, badArgs.code());
        assertEquals(CommandCodes.MSG_INVALID_ARGS, badArgs.messageKey());
        assertEquals(2, source.reads(), "invalid arguments are rejected before reading rows");

        source.setFailing(true);
        CommandResult throwing = bus.execute(new RtsCommand(ids.next(), "rts2.status", Map.of(),
                CommandOrigin.CHAT, ACTOR));
        assertFalse(throwing.accepted());
        assertEquals(CommandCodes.RTS_CMD_001, throwing.code());
        assertEquals(CommandCodes.MSG_FAILED, throwing.messageKey());
        assertEquals("ERROR", sink.last().severity().name());
        assertEquals(3, source.reads());
    }

    @Test
    void builtinStatusWithoutSourceFailsExplicitlyWith002() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        BuiltinRts2Commands.register(registry, null, new FakeServices(), VERSION);
        CommandBusImpl bus = newBus(registry, new InMemoryCommandLog(), sink, 0L);
        CommandResult result = bus.execute(new RtsCommand(new FixedIds(10L).next(), "rts2.status",
                Map.of(), CommandOrigin.CHAT, ACTOR));
        assertFalse(result.accepted());
        assertEquals(CommandCodes.RTS_CMD_002, result.code());
        assertEquals(CommandCodes.MSG_NOT_READY, result.messageKey());
        assertEquals("WARN", sink.last().severity().name());
    }

    @Test
    void builtinStopRequestsEmergencyStopWithCurrentTickAndIsIdempotentPerCommandId() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        FakePlayerControl player = new FakePlayerControl();
        FakeServices services = new FakeServices().with(PlayerControl.class, player);
        BuiltinRts2Commands.register(registry, new FakeStatusSource(), services, VERSION);
        TickCounter ticker = new TickCounter(120L);
        InMemoryCommandLog log = new InMemoryCommandLog();
        CommandBusImpl bus = new CommandBusImpl(SCOPE, registry, log, sink, ALWAYS_MAIN, ticker,
                new FixedClock(77L), "stop-session");
        FixedIds ids = new FixedIds(20L);
        CommandId id = ids.next();

        CommandResult stop = bus.execute(new RtsCommand(id, "rts2.stop", Map.of(), CommandOrigin.CHAT, ACTOR));

        assertTrue(stop.accepted());
        assertEquals("", stop.code());
        assertEquals(CommandCodes.MSG_STOP_ACCEPTED, stop.messageKey());
        assertEquals("STOPPED", stop.data().get("player.owner"));
        assertEquals(1, player.emergencyStopCalls());
        assertEquals(120L, player.lastEmergencyStopTick());
        assertEquals(Optional.of(stop), bus.lookup(id));

        CommandResult replay = bus.execute(new RtsCommand(id, "rts2.stop", Map.of(), CommandOrigin.CHAT, ACTOR));
        assertEquals(stop, replay);
        assertEquals(1, player.emergencyStopCalls(), "same CommandId does not repeat the stop request");
        assertEquals(2, log.appendCalls());

        CommandResult invalidArgs = bus.execute(new RtsCommand(ids.next(), "rts2.stop", Map.of("force", "1"),
                CommandOrigin.CHAT, ACTOR));
        assertFalse(invalidArgs.accepted());
        assertEquals(CommandCodes.RTS_CORE_013, invalidArgs.code());
        assertEquals(CommandCodes.MSG_INVALID_ARGS, invalidArgs.messageKey());
        assertEquals(1, player.emergencyStopCalls());
    }

    @Test
    void builtinStopWithoutPlayerControlReportsUnavailableAndNeverClaimsSuccess() {
        RecordingSink sink = new RecordingSink();
        CommandRegistryImpl registry = new CommandRegistryImpl(sink);
        BuiltinRts2Commands.register(registry, new FakeStatusSource(), new FakeServices(), VERSION);
        CommandBusImpl bus = newBus(registry, new InMemoryCommandLog(), sink, 10L);
        CommandResult result = bus.execute(new RtsCommand(new FixedIds(30L).next(), "rts2.stop",
                Map.of(), CommandOrigin.CHAT, ACTOR));
        assertFalse(result.accepted());
        assertEquals(CommandCodes.RTS_CMD_002, result.code());
        assertEquals(CommandCodes.MSG_STOP_UNAVAILABLE, result.messageKey());
        assertTrue(result.data().isEmpty());
        assertEquals("WARN", sink.last().severity().name());
        assertEquals("RTS-CMD-002", sink.last().reasonCode());
    }

    private static CommandBusImpl newBus(CommandRegistryImpl registry, InMemoryCommandLog log,
            RecordingSink sink, long tick) {
        return new CommandBusImpl(SCOPE, registry, log, sink, ALWAYS_MAIN, new TickCounter(tick),
                new FixedClock(456L), "rts2-session");
    }

    private static void assertThrowsUnsupported(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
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

    private static final class FakeServices implements RtsServices {
        private final Map<Class<?>, Object> services = new LinkedHashMap<>();

        <T> FakeServices with(Class<T> type, T service) {
            services.put(type, service);
            return this;
        }

        @Override
        public <T> Optional<T> find(Class<T> type) {
            return Optional.ofNullable(services.get(type)).map(type::cast);
        }

        @Override
        public <T> T require(Class<T> type) {
            return find(type).orElseThrow(() -> new IllegalStateException("missing " + type.getName()));
        }

        @Override
        public boolean has(Class<?> type) {
            return services.containsKey(type);
        }
    }
}
