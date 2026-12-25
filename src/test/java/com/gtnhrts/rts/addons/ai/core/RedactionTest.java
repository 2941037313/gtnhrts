package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.config.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.testkit.McTestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RedactionTest {
    @Test void p009StoreRoundTripScopeIsolationNoPlaintextAndCorruptionFailClosed(@TempDir Path temp) throws Exception {
        List<DiagnosticEvent> events = new ArrayList<>();
        DiagnosticSink sink = events::add;
        KindRegistry kinds = new KindRegistry();
        kinds.register(new KindSpec(AiStore.KIND, Set.of(ScopeKind.SOLO), false, FailurePolicy.FAIL_CLOSED, "ai", false, 1024 * 1024, 2));
        DataRoot root = DataRoot.of(temp.resolve("game"));
        Clock clock = Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneOffset.UTC);
        DataStoreImpl ds = new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink, "test-session");
        ScopeId solo = ScopeId.solo("save-a"); ScopeId other = ScopeId.solo("save-b");
        AiStore store = new AiStore(ds, solo, sink);
        ToolCallRequest write = AiTestFixtures.request("persist-1", "ai.write", "block:Alice Smith secret");
        assertTrue(store.save(write, ToolRequestState.PENDING)); assertTrue(store.save(write, ToolRequestState.APPROVED));
        AiStore restarted = new AiStore(new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink, "restart"), solo, sink);
        AiStore.StoredRequest loaded = restarted.find("persist-1");
        assertNotNull(loaded); assertEquals(ToolRequestState.APPROVED, loaded.state());
        assertEquals(ApprovalService.hashCanonical(write.args()), loaded.argsHash());
        assertEquals(ApprovalService.hashCanonical(write.plan()), loaded.planHash());
        assertTrue(new AiStore(new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink, "other-scope"), other, sink).all().isEmpty());
        assertTrue(restarted.save(AiTestFixtures.request("persist-2", "ai.read", "new"), ToolRequestState.APPROVED));
        assertNotNull(new AiStore(new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink, "again"), solo, sink).find("persist-2"));
        StringBuilder disk = new StringBuilder();
        try (Stream<Path> paths = Files.walk(temp.resolve("game"))) {
            for (Path p : paths.filter(Files::isRegularFile).toList()) disk.append(new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1));
        }
        String all = disk.toString();
        for (String raw : List.of("RAW_ARG_SECRET_130", "doThing", "Alice Smith", "player:alice", "session-1")) assertFalse(all.contains(raw), raw);
        assertFalse(restarted.all().toString().contains("RAW_ARG_SECRET_130"));
        // Injected store failure: reload marks unavailable and saves fail-closed with only diagnostics codes.
        events.clear();
        DataStore failing = (DataStore) java.lang.reflect.Proxy.newProxyInstance(DataStore.class.getClassLoader(), new Class<?>[]{DataStore.class},
                (proxy, method, args) -> { throw new IllegalStateException("injected store failure"); });
        AiStore unavailable = new AiStore(failing, solo, sink);
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-002")));
        boolean refused = unavailable.save(write, ToolRequestState.EXECUTING);
        assertFalse(refused); assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-AI-003")));
        assertNotNull(restarted.find("persist-1"), "failed store must not alter last-good projection");
    }
    @Test void circuitOpensAfterThreeFailuresForSixtySecondsWithDiagnosticAndRecovers() {
        List<DiagnosticEvent> events = new ArrayList<>();
        McTestClock clock = new McTestClock(1000); ToolCircuitBreaker breaker = new ToolCircuitBreaker(clock, events::add);
        ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), new ApprovalService());
        int[] calls = {0};
        ToolGateway gateway = new ToolGateway(m, new ApprovalService(), (r, id) -> { calls[0]++; return new ToolGateway.Receipt(false, ToolRequestState.FAILED, "rejected"); }, breaker);
        for (int i = 1; i <= 3; i++) { m.request(AiTestFixtures.request("r" + i, "ai.read", "t" + i)); assertEquals(ToolRequestState.FAILED, gateway.execute("r" + i, null, i).state()); }
        assertEquals(3, calls[0]); assertTrue(breaker.isOpen("ai.read")); assertEquals(61000, breaker.opensUntil("ai.read"));
        assertEquals(1, events.stream().filter(e -> e.reasonCode().equals("RTS-AI-004")).count());
        m.request(AiTestFixtures.request("r4", "ai.read", "t4"));
        ToolRequestMachine.Transition blocked = gateway.execute("r4", null, 4);
        assertFalse(blocked.accepted()); assertEquals("CIRCUIT_OPEN", blocked.code()); assertEquals(ToolRequestState.APPROVED, blocked.state()); assertEquals(3, calls[0]);
        m.requestWithApproval(AiTestFixtures.request("w1", "ai.write", "t5"), "ap-w1", 10000); assertEquals(ToolRequestState.PENDING, m.state("w1").orElseThrow(), "other tools stay available");
        clock.advanceMillis(59999); assertFalse(breaker.allow("ai.read")); clock.advanceMillis(1); assertTrue(breaker.allow("ai.read"));
        assertEquals(ToolRequestState.FAILED, gateway.execute("r4", null, 5).state()); assertEquals(4, calls[0]);
    }
    @Test void configAdapterUsesAdjudicatedFourSegmentKeysDefaultsClosedAndSecretExistenceOnly() {
        Map<String, Object> values = new LinkedHashMap<>(); Set<String> secrets = new HashSet<>();
        ConfigService c = new ConfigService() {
            public ConfigSnapshot snapshot() { return new ConfigSnapshot(1, values); }
            @SuppressWarnings("unchecked") public <T> T value(String k, Class<T> type) { Object v = values.get(k); return v != null && type.isInstance(v) ? (T) v : null; }
            public boolean secretConfigured(String k) { return secrets.contains(k); }
            public ConfigUpdate set(String k, Object v) { throw new UnsupportedOperationException(); }
            public void reload() {}
        };
        AiCoreConfig.Settings off = new AiCoreConfig(c).read();
        assertFalse(off.enabled()); assertFalse(off.apiKeyConfigured()); assertFalse(off.localTokenConfigured());
        values.put(AiCoreConfig.ENABLED, true); values.put(AiCoreConfig.MODEL, "local-model"); values.put(AiCoreConfig.MAX_TOOL_ROUNDS, 9); values.put(AiCoreConfig.PORT, 26000);
        secrets.add("rts.ai.apiKey"); secrets.add("rts.ai.token");
        AiCoreConfig.Settings on = new AiCoreConfig(c).read();
        assertTrue(on.enabled()); assertEquals("local-model", on.model()); assertEquals(9, on.maxToolRounds()); assertEquals(26000, on.port());
        assertTrue(on.apiKeyConfigured()); assertTrue(on.localTokenConfigured());
        assertFalse(on.toString().contains("apiKeyValue"));
        ConfigService broken = new ConfigService() {
            public ConfigSnapshot snapshot() { throw new IllegalStateException("unreadable"); }
            public <T> T value(String k, Class<T> t) { throw new IllegalStateException("unreadable"); }
            public boolean secretConfigured(String k) { throw new IllegalStateException("unreadable"); }
            public ConfigUpdate set(String k, Object v) { throw new IllegalStateException(); }
            public void reload() {}
        };
        AiCoreConfig.Settings failed = new AiCoreConfig(broken).read();
        assertFalse(failed.enabled()); assertFalse(failed.apiKeyConfigured());
    }
}
