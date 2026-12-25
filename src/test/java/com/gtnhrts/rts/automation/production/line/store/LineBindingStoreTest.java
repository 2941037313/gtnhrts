package com.gtnhrts.rts.automation.production.line.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.automation.production.line.store.LineBindingValidator.Rejection;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LineBindingStoreTest {
    @Test
    void threeModesRoundTripThroughRealP009ReopenAndOtherScopeIsEmpty(@TempDir Path tempDir) throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        assertEquals(LoadState.READY, f.bindings.state());
        assertTrue(f.bindings.snapshot().bindings().isEmpty());
        assertEquals(0L, f.bindings.snapshot().revision());
        assertNull(f.bindings.checksum());
        assertEquals("production/line/bindings", LineBindingStore.NAMESPACE);
        assertEquals("production/line/external-io", ExternalIoStore.NAMESPACE);
        assertEquals("production/line/passive", PassiveLineStore.NAMESPACE);

        LineBinding proxy = proxy("line-proxy", 1, true);
        LineBinding box = blackBox("line-box", 1, false);
        List<String> keys = List.of("gt:ingot", "gt:dust", "gt:tiny_dust");
        LineBinding passive = passiveBinding("line-passive", 1, keys);
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        assertTrue(f.bindings.upsertBinding(box).isEmpty());
        assertTrue(f.bindings.upsertBinding(passive).isEmpty());
        assertEquals(List.of(proxy, box, passive), f.bindings.all());
        assertEquals(3L, f.bindings.snapshot().revision());
        assertNotNull(f.bindings.checksum());
        assertEquals(proxy, f.bindings.binding("line-proxy").orElseThrow());
        assertEquals(keys, f.bindings.binding("line-passive").orElseThrow().passiveOutputKeys(),
                "passiveOutputKeys preserved verbatim and in order");
        assertEquals("recipe/proxy_1", proxy.recipeRef());
        assertEquals("recipe.black_box", box.recipeRef());

        Map<String, Integer> baseline = new LinkedHashMap<>();
        baseline.put("gt:dust", 7);
        baseline.put("gt:ingot", 12);
        ExternalIoBinding input = external("io-in", "line-proxy", IoRole.INPUT, proxy.inPort(), baseline, 123L);
        ExternalIoBinding output = external("io-out", "line-proxy", IoRole.OUTPUT, proxy.outPort(), Map.of(), 0L);
        ExternalIoBinding passiveOut = external("io-passive", "line-passive", IoRole.PASSIVE_OUTPUT,
                passive.outPort(), Map.of("gt:dust", 3), 9L);
        assertTrue(f.externalIo.upsert(input, proxy).isEmpty());
        assertTrue(f.externalIo.upsert(output, proxy).isEmpty());
        assertTrue(f.externalIo.upsert(passiveOut, passive).isEmpty());
        assertEquals(List.of(input, output, passiveOut), f.externalIo.all());
        assertEquals(3L, f.externalIo.snapshot().revision());
        assertEquals(new ExternalIoStore.Baseline(Map.of("gt:dust", 7, "gt:ingot", 12), 123L),
                f.externalIo.baseline("io-in").orElseThrow());

        PassiveLine record = new PassiveLine("line-passive", "recipe/passive", keys, false);
        assertTrue(f.passive.upsert(record).isEmpty());
        assertEquals(List.of(record), f.passive.all());
        assertFalse(record.predictable());
        assertFalse(f.passive.snapshot().supplyOrInventory());
        assertEquals(keys, f.passive.passive("line-passive").orElseThrow().outputKeys());
        assertThrows(IllegalArgumentException.class, () -> new PassiveLine("x", "r", keys, true));

        String bindingsChecksum = f.bindings.checksum();
        String externalChecksum = f.externalIo.checksum();
        String passiveChecksum = f.passive.checksum();
        f.reopen();
        assertEquals(LoadState.READY, f.bindings.state());
        assertEquals(List.of(proxy, box, passive), f.bindings.all());
        assertEquals(3L, f.bindings.snapshot().revision());
        assertEquals(bindingsChecksum, f.bindings.checksum());
        assertEquals(List.of(input, output, passiveOut), f.externalIo.all());
        assertEquals(externalChecksum, f.externalIo.checksum());
        assertEquals(List.of(record), f.passive.all());
        assertEquals(passiveChecksum, f.passive.checksum());
        assertTrue(f.bindings.loadIssues().isEmpty());
        assertTrue(f.externalIo.loadIssues().isEmpty());
        assertTrue(f.passive.loadIssues().isEmpty());

        Path filesRoot = f.rootDirectory();
        long persisted = Files.walk(filesRoot).filter(Files::isRegularFile).count();
        assertTrue(persisted >= 3, "three scoped P009 datasets persisted below DataRoot");
        String allPaths;
        try (var walk = Files.walk(filesRoot)) {
            allPaths = walk.map(p -> filesRoot.relativize(p).toString().replace('\\', '/'))
                    .reduce("", (a, b) -> a + "\n" + b);
        } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
        }
        assertTrue(allPaths.contains("production-line-bindings"), allPaths);
        assertTrue(allPaths.contains("production-line-external-io"), allPaths);
        assertTrue(allPaths.contains("production-line-passive"), allPaths);

        ScopeId other = ScopeId.solo("OtherWorld");
        LineBindingStore otherStore = new LineBindingStore(f.dataStore, other, f.diagnostics::add);
        assertEquals(LoadState.READY, otherStore.state());
        assertTrue(otherStore.all().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> otherStore.snapshot(f.scope));
        otherStore.close();
    }

    @Test
    void upsertVersionMonotonicValidationAndNoWriteOnEqual(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding first = proxy("line-a", 2, true);
        assertTrue(f.bindings.upsertBinding(first).isEmpty());
        String checksum = f.bindings.checksum();
        long revision = f.bindings.snapshot().revision();
        assertTrue(f.bindings.upsertBinding(first).isEmpty());
        assertEquals(checksum, f.bindings.checksum(), "equal upsert must not write");
        assertEquals(revision, f.bindings.snapshot().revision());

        LineBinding sameVersionChange = new LineBinding("line-a", "changed", LineMode.PROXY, true, 0,
                first.machinePos(), first.inPort(), first.outPort(), first.recipeRef(), List.of(), 2);
        Rejection staleVersion = f.bindings.upsertBinding(sameVersionChange).orElseThrow();
        assertEquals("RTS-EXEC-014", staleVersion.code());
        assertEquals("version_not_increasing", staleVersion.reason());
        assertEquals(first, f.bindings.binding("line-a").orElseThrow());
        assertEquals(checksum, f.bindings.checksum());
        assertEquals(revision, f.bindings.snapshot().revision());

        List<LineBinding> invalid = List.of(
                new LineBinding("bad-1", "bad", LineMode.PROXY, true, 0, first.machinePos(), first.inPort(),
                        first.outPort(), first.recipeRef(), List.of("unexpected"), 1),
                new LineBinding("bad-2", "bad", LineMode.PROXY, true, 0, first.machinePos(), first.inPort(),
                        first.inPort(), first.recipeRef(), List.of(), 1),
                new LineBinding("bad-3", "bad", LineMode.BLACK_BOX, true, -1, first.machinePos(), first.inPort(),
                        first.outPort(), first.recipeRef(), List.of(), 1),
                new LineBinding("bad-4", "bad", LineMode.PASSIVE, true, 0, first.machinePos(), first.inPort(),
                        first.outPort(), first.recipeRef(), List.of(), 1),
                new LineBinding("bad-5", "bad", LineMode.BLACK_BOX, true, 0, first.machinePos(), first.inPort(),
                        first.outPort(), first.recipeRef(), List.of("k"), 1));
        String[] reasons = {"invalid_binding", "invalid_binding", "invalid_dimension", "invalid_passive_binding",
                "invalid_binding"};
        for (int i = 0; i < invalid.size(); i++) {
            Rejection rejection = f.bindings.upsertBinding(invalid.get(i)).orElseThrow();
            assertEquals("RTS-EXEC-014", rejection.code());
            assertEquals(reasons[i], rejection.reason(), "invalid case " + i);
        }
        assertEquals(List.of(first), f.bindings.all());
        assertEquals(checksum, f.bindings.checksum());
        assertEquals(revision, f.bindings.snapshot().revision());

        LineBinding next = new LineBinding("line-a", "Line A v3", LineMode.PROXY, true, 0,
                new GridPos(5, 64, 5), new GridPos(6, 64, 5), new GridPos(7, 64, 5), "recipe/proxy_3",
                List.of(), 3);
        assertTrue(f.bindings.upsertBinding(next).isEmpty());
        assertEquals(next, f.bindings.binding("line-a").orElseThrow());
        assertEquals(revision + 1L, f.bindings.snapshot().revision());
        assertNotEquals(checksum, f.bindings.checksum());
    }

    @Test
    void disableAndReenableOnlyChangeEnabledBitAndKeepBaselineKeysVersion(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = proxy("line-a", 1, true);
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        ExternalIoBinding baseline = external("io-a", "line-a", IoRole.INPUT, proxy.inPort(),
                Map.of("gt:ingot", 4), 55L);
        assertTrue(f.externalIo.upsert(baseline, proxy).isEmpty());
        String externalChecksum = f.externalIo.checksum();

        assertTrue(f.bindings.setEnabled("line-a", false).isEmpty());
        LineBinding disabled = f.bindings.binding("line-a").orElseThrow();
        assertFalse(disabled.enabled());
        assertEquals(1, disabled.version(), "enable bit change does not rewrite version");
        assertEquals(proxy.name(), disabled.name());
        assertEquals(proxy.recipeRef(), disabled.recipeRef());
        assertEquals(proxy.inPort(), disabled.inPort());
        assertEquals(proxy.outPort(), disabled.outPort());
        assertEquals(proxy.passiveOutputKeys(), disabled.passiveOutputKeys());
        assertEquals(2L, f.bindings.snapshot().revision());
        assertEquals(baseline, f.externalIo.external("io-a").orElseThrow(), "disable keeps external record/baseline");
        assertEquals(externalChecksum, f.externalIo.checksum());
        String disabledChecksum = f.bindings.checksum();
        assertTrue(f.bindings.setEnabled("line-a", false).isEmpty());
        assertEquals(disabledChecksum, f.bindings.checksum(), "no write when enable bit already false");

        assertTrue(f.bindings.setEnabled("line-a", true).isEmpty());
        LineBinding reenabled = f.bindings.binding("line-a").orElseThrow();
        assertTrue(reenabled.enabled());
        assertEquals(1, reenabled.version());
        assertEquals(baseline, f.externalIo.external("io-a").orElseThrow());
        assertEquals(3L, f.bindings.snapshot().revision());
        assertTrue(f.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".confirmation-required")
                && e.fields().get("lineId").equals("line-a")),
                "re-enable announces that fresh live confirmation is required");

        Rejection missing = f.bindings.setEnabled("missing", true).orElseThrow();
        assertEquals("binding_not_found", missing.reason());
        assertEquals("RTS-EXEC-014", missing.code());
    }

    @Test
    void deleteIsExplicitOnlyRefusedWhileInFlightAndDoesNotAutoDeleteExternalRows(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = proxy("line-a", 1, true);
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        ExternalIoBinding io = external("io-a", "line-a", IoRole.INPUT, proxy.inPort(), Map.of("gt:ingot", 2), 8L);
        assertTrue(f.externalIo.upsert(io, proxy).isEmpty());
        long rev = f.bindings.snapshot().revision();
        String checksum = f.bindings.checksum();

        Rejection unconfirmed = f.bindings.removeBinding("line-a", false, false).orElseThrow();
        assertEquals("RTS-EXEC-014", unconfirmed.code());
        assertEquals("explicit_confirmation_required", unconfirmed.reason());
        Rejection busy = f.bindings.removeBinding("line-a", true, true).orElseThrow();
        assertEquals("RTS-EXEC-013", busy.code());
        assertEquals("in_flight_or_unfinished", busy.reason());
        assertEquals(proxy, f.bindings.binding("line-a").orElseThrow());
        assertEquals(rev, f.bindings.snapshot().revision());
        assertEquals(checksum, f.bindings.checksum());

        assertTrue(f.bindings.removeBinding("line-a", true, false).isEmpty());
        assertTrue(f.bindings.binding("line-a").isEmpty());
        assertEquals(rev + 1L, f.bindings.snapshot().revision());
        assertEquals(io, f.externalIo.external("io-a").orElseThrow(), "explicit binding delete leaves external row");
        assertEquals(Map.of("gt:ingot", 2), f.externalIo.baseline("io-a").orElseThrow().counts());
        assertEquals("binding_not_found", f.bindings.removeBinding("line-a", true, false).orElseThrow().reason());
        f.reopen();
        assertTrue(f.bindings.all().isEmpty());
        assertEquals(List.of(io), f.externalIo.all());
    }

    @Test
    void rebindRequiresNewVersionAndInvalidatesOnlyThatLinesExternalBaselines(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding a = proxy("line-a", 1, true);
        LineBinding b = proxy("line-b", 1, true);
        assertTrue(f.bindings.upsertBinding(a).isEmpty());
        assertTrue(f.bindings.upsertBinding(b).isEmpty());
        ExternalIoBinding aInput = external("io-a-in", "line-a", IoRole.INPUT, a.inPort(), Map.of("gt:ingot", 5), 10L);
        ExternalIoBinding aOut = external("io-a-out", "line-a", IoRole.OUTPUT, a.outPort(), Map.of("gt:dust", 2), 11L);
        ExternalIoBinding bIn = external("io-b-in", "line-b", IoRole.INPUT, b.inPort(), Map.of("gt:ingot", 9), 12L);
        assertTrue(f.externalIo.upsert(aInput, a).isEmpty());
        assertTrue(f.externalIo.upsert(aOut, a).isEmpty());
        assertTrue(f.externalIo.upsert(bIn, b).isEmpty());

        Rejection sameVersion = f.bindings.rebind(a, f.externalIo).orElseThrow();
        assertEquals("version_not_increasing", sameVersion.reason());
        assertEquals(a, f.bindings.binding("line-a").orElseThrow());
        assertEquals(Map.of("gt:ingot", 5), f.externalIo.baseline("io-a-in").orElseThrow().counts());

        LineBinding v2 = new LineBinding("line-a", "Line A moved", LineMode.PROXY, true, 0,
                new GridPos(20, 64, 20), new GridPos(21, 64, 20), new GridPos(22, 64, 20), "recipe/proxy_2",
                List.of(), 2);
        ExternalIoStore unavailable = null;
        assertEquals("external_store_unavailable",
                f.bindings.rebind(v2, unavailable).orElseThrow().reason());
        assertEquals(a, f.bindings.binding("line-a").orElseThrow());
        assertTrue(f.bindings.rebind(v2, f.externalIo).isEmpty());
        assertEquals(v2, f.bindings.binding("line-a").orElseThrow());
        assertEquals(2, f.bindings.binding("line-a").orElseThrow().version());
        for (String id : List.of("io-a-in", "io-a-out")) {
            ExternalIoBinding old = f.externalIo.external(id).orElseThrow();
            assertTrue(old.baseline().isEmpty(), id + " old baseline is not retained as current");
            assertEquals(0L, old.observedAt(), id + " timestamp reset for P070 rebuild");
            assertEquals("line-a", old.lineId());
        }
        assertEquals(new ExternalIoStore.Baseline(Map.of("gt:ingot", 9), 12L),
                f.externalIo.baseline("io-b-in").orElseThrow(), "other line unaffected");
        f.reopen();
        assertTrue(f.externalIo.baseline("io-a-in").orElseThrow().counts().isEmpty(),
                "invalidated baseline persists across reload");
        assertEquals(v2, f.bindings.binding("line-a").orElseThrow());
    }

    @Test
    void externalIoValidatesLiveBindingRoleAndStoresBaselinesVerbatim(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = proxy("line-a", 1, true);
        LineBinding passive = passiveBinding("line-p", 1, List.of("gt:ingot"));
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        assertTrue(f.bindings.upsertBinding(passive).isEmpty());
        assertEquals(LoadState.READY, f.externalIo.state());
        assertEquals(0L, f.externalIo.snapshot().revision());

        ExternalIoBinding input = external("io-in", "line-a", IoRole.INPUT, proxy.inPort(), Map.of(), 0L);
        ExternalIoBinding out = external("io-out", "line-a", IoRole.OUTPUT, proxy.outPort(), Map.of(), 0L);
        Rejection missingLine = f.externalIo.upsert(input, null).orElseThrow();
        assertEquals("external_line_missing", missingLine.reason());
        ExternalIoBinding wrongId = external("io-w", "line-b", IoRole.INPUT, proxy.inPort(), Map.of(), 0L);
        assertEquals("external_line_mismatch", f.externalIo.upsert(wrongId, proxy).orElseThrow().reason());
        ExternalIoBinding wrongInputPort = external("io-w", "line-a", IoRole.INPUT, proxy.outPort(), Map.of(), 0L);
        assertEquals("role_mismatch", f.externalIo.upsert(wrongInputPort, proxy).orElseThrow().reason());
        ExternalIoBinding wrongOutputPort = external("io-w", "line-a", IoRole.OUTPUT, proxy.inPort(), Map.of(), 0L);
        assertEquals("role_mismatch", f.externalIo.upsert(wrongOutputPort, proxy).orElseThrow().reason());
        ExternalIoBinding wrongPassiveRole = external("io-w", "line-a", IoRole.PASSIVE_OUTPUT, proxy.outPort(),
                Map.of(), 0L);
        assertEquals("role_mismatch", f.externalIo.upsert(wrongPassiveRole, proxy).orElseThrow().reason());
        ExternalIoBinding normalOutputOnPassive = external("io-w", "line-p", IoRole.OUTPUT, passive.outPort(),
                Map.of(), 0L);
        assertEquals("role_mismatch", f.externalIo.upsert(normalOutputOnPassive, passive).orElseThrow().reason());
        assertTrue(f.externalIo.all().isEmpty());
        assertEquals(0L, f.externalIo.snapshot().revision());

        Map<String, Integer> baseline = new LinkedHashMap<>();
        baseline.put("gt:dust", 4);
        baseline.put("gt:ingot", 11);
        input = external("io-in", "line-a", IoRole.INPUT, proxy.inPort(), baseline, 0L);
        assertTrue(f.externalIo.upsert(input, proxy).isEmpty());
        assertTrue(f.externalIo.upsert(out, proxy).isEmpty());
        assertEquals(2L, f.externalIo.snapshot().revision());
        assertEquals(Map.of("gt:dust", 4, "gt:ingot", 11), f.externalIo.baseline("io-in").orElseThrow().counts());
        Rejection negative = f.externalIo.updateBaseline("io-in", Map.of("gt:ingot", -1), 99L, proxy).orElseThrow();
        assertEquals("invalid_external_io", negative.reason());
        assertEquals(11, f.externalIo.baseline("io-in").orElseThrow().counts().get("gt:ingot"));
        assertTrue(f.externalIo.updateBaseline("io-in", Map.of("gt:ingot", 9), 88L, proxy).isEmpty());
        assertEquals(3L, f.externalIo.snapshot().revision());
        assertEquals(new ExternalIoStore.Baseline(Map.of("gt:ingot", 9), 88L),
                f.externalIo.baseline("io-in").orElseThrow());
        assertEquals("external_binding_not_found",
                f.externalIo.updateBaseline("missing", Map.of(), 1L, proxy).orElseThrow().reason());
        Rejection deleteUnconfirmed = f.externalIo.removeExternal("io-out", false).orElseThrow();
        assertEquals("explicit_confirmation_required", deleteUnconfirmed.reason());
        assertTrue(f.externalIo.removeExternal("io-out", true).isEmpty());
        assertEquals(1, f.externalIo.all().size());
        f.reopen();
        assertEquals(Map.of("gt:ingot", 9), f.externalIo.baseline("io-in").orElseThrow().counts());
        assertEquals(88L, f.externalIo.baseline("io-in").orElseThrow().observedAt());
    }

    static LineBinding proxy(String id, int version, boolean enabled) {
        return new LineBinding(id, "Name " + id, LineMode.PROXY, enabled, 0, new GridPos(1, 64, 1),
                new GridPos(2, 64, 1), new GridPos(3, 64, 1), "recipe/proxy_1", List.of(), version);
    }

    static LineBinding blackBox(String id, int version, boolean enabled) {
        return new LineBinding(id, "Black " + id, LineMode.BLACK_BOX, enabled, 7, new GridPos(10, 70, -2),
                new GridPos(11, 70, -2), new GridPos(12, 70, -2), "recipe.black_box", List.of(), version);
    }

    static LineBinding passiveBinding(String id, int version, List<String> keys) {
        return new LineBinding(id, "Passive " + id, LineMode.PASSIVE, true, 0, new GridPos(30, 64, 30),
                new GridPos(31, 64, 30), new GridPos(32, 64, 30), "recipe.passive", keys, version);
    }

    static ExternalIoBinding external(String id, String line, IoRole role, GridPos port, Map<String, Integer> baseline,
            long observedAt) {
        return new ExternalIoBinding(id, line, role, port, baseline, observedAt);
    }
}

/** Real P009 DataStoreImpl over @TempDir for line-store tests; no Minecraft client is started. */
final class LineStoreFixture {
    final Path rootDir;
    final ScopeId scope = ScopeId.solo("P069LineStoreWorld");
    final List<DiagnosticEvent> diagnostics = new ArrayList<>();
    DataStoreImpl dataStore;
    LineBindingStore bindings;
    ExternalIoStore externalIo;
    PassiveLineStore passive;

    LineStoreFixture(Path tempDir) {
        this.rootDir = tempDir.resolve("root");
        open("p069-session");
    }

    private void open(String session) {
        DataStoreImpl store = newDataStore(session);
        this.dataStore = store;
        this.bindings = new LineBindingStore(store, scope, diagnostics::add);
        this.externalIo = new ExternalIoStore(store, scope, diagnostics::add);
        this.passive = new PassiveLineStore(store, scope, diagnostics::add);
    }

    DataStoreImpl newDataStore(String session) {
        KindRegistry kinds = new KindRegistry();
        LineBindingStore.registerKind(kinds);
        ExternalIoStore.registerKind(kinds);
        PassiveLineStore.registerKind(kinds);
        Clock clock = Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC);
        return new DataStoreImpl(new DataRoot(rootDir), kinds, new NioStoreFileOps(), clock, diagnostics::add, session);
    }

    void reopen() {
        bindings.close();
        externalIo.close();
        passive.close();
        open("p069-reopen");
    }

    Path rootDirectory() {
        return rootDir;
    }
}
