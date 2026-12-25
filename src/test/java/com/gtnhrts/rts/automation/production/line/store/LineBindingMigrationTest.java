package com.gtnhrts.rts.automation.production.line.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LineBindingMigrationTest {
    @Test
    void legacySchema1AllThreeDatasetsMigrateThroughP009WithRevisionIncrementAndFidelity(@TempDir Path tempDir)
            throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = LineBindingStoreTest.proxy("line-proxy", 1, true);
        LineBinding box = LineBindingStoreTest.blackBox("line-box", 4, false);
        LineBinding passive = LineBindingStoreTest.passiveBinding("line-passive", 1,
                List.of("gt:ingot", "gt:dust"));
        List<LineBinding> legacyBindings = List.of(proxy, box, passive);
        ExternalIoBinding input = LineBindingStoreTest.external("io-in", "line-proxy", IoRole.INPUT, proxy.inPort(),
                Map.of("gt:ingot", 9), 17L);
        ExternalIoBinding passiveOut = LineBindingStoreTest.external("io-passive", "line-passive",
                IoRole.PASSIVE_OUTPUT, passive.outPort(), Map.of("gt:dust", 2), 18L);
        List<ExternalIoBinding> legacyExternal = List.of(input, passiveOut);
        PassiveLine legacyPassive = new PassiveLine("line-passive", "recipe.passive",
                List.of("gt:ingot", "gt:dust"), false);

        LineStoreCodec legacyCodec = LineStoreCodec.legacy();
        assertEquals(1, legacyCodec.dataVersion());
        StoreHandle<Document> h = f.newDataStore("legacy-writer").handle(LineBindingStore.key(f.scope),
                legacyCodec);
        {
            assertNotNull(h.save(new Document(1, 5L, legacyBindings, List.of(), List.of(), List.of()), null));
            h.close();
        }
        h = f.newDataStore("legacy-writer").handle(ExternalIoStore.key(f.scope), legacyCodec);
        {
            assertNotNull(h.save(new Document(1, 3L, List.of(), legacyExternal, List.of(), List.of()), null));
            h.close();
        }
        h = f.newDataStore("legacy-writer").handle(PassiveLineStore.key(f.scope), legacyCodec);
        {
            assertNotNull(h.save(new Document(1, 2L, List.of(), List.of(), List.of(legacyPassive), List.of()), null));
            h.close();
        }

        f.reopen();
        assertEquals(LoadState.READY, f.bindings.state(),
                "issues=" + f.bindings.loadIssues() + " diagnostics="
                        + f.diagnostics.stream().map(e -> e.reasonCode() + e.fields()).toList());
        assertEquals(List.of(proxy, box, passive), f.bindings.all(), "all three modes survive migration");
        assertEquals(6L, f.bindings.snapshot().revision(), "legacy revision 5 increments to 6");
        assertNotNull(f.bindings.checksum());
        assertEquals(LoadState.READY, f.externalIo.state());
        assertEquals(legacyExternal, f.externalIo.all());
        assertEquals(Map.of("gt:ingot", 9), f.externalIo.baseline("io-in").orElseThrow().counts());
        assertEquals(17L, f.externalIo.baseline("io-in").orElseThrow().observedAt());
        assertEquals(4L, f.externalIo.snapshot().revision(), "legacy revision 3 increments to 4");
        assertEquals(LoadState.READY, f.passive.state());
        assertEquals(List.of(legacyPassive), f.passive.all());
        assertEquals(List.of("gt:ingot", "gt:dust"), f.passive.all().get(0).outputKeys());
        assertFalse(f.passive.all().get(0).predictable());
        assertEquals(3L, f.passive.snapshot().revision(), "legacy revision 2 increments to 3");
        assertTrue(f.bindings.loadIssues().isEmpty());
        assertTrue(f.externalIo.loadIssues().isEmpty());
        assertTrue(f.passive.loadIssues().isEmpty());
        assertEquals(3, f.diagnostics.stream().filter(e -> e.reasonCode().endsWith(".migrated")).count());
        long migratedEvents = f.diagnostics.stream().filter(e -> e.reasonCode().endsWith(".migrated")).count();

        // Envelope is now current schema; a second reload is a plain current load, no revision bump.
        f.reopen();
        assertEquals(6L, f.bindings.snapshot().revision());
        assertEquals(List.of(proxy, box, passive), f.bindings.all());
        assertEquals(4L, f.externalIo.snapshot().revision());
        assertEquals(3L, f.passive.snapshot().revision());
        assertEquals(migratedEvents, f.diagnostics.stream().filter(e -> e.reasonCode().endsWith(".migrated")).count(),
                "already migrated data is not migrated again");
    }

    @Test
    void invalidLegacyRecordRejectsWholeMigrationAndPreservesOriginalBytes(@TempDir Path tempDir) throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding invalid = new LineBinding("bad-legacy", "Invalid legacy", LineMode.PROXY, true, 0,
                new GridPos(1, 64, 1), new GridPos(2, 64, 1), new GridPos(3, 64, 1), "recipe.legacy",
                List.of("unexpected-on-proxy"), 2);
        StoreHandle<Document> h = f.newDataStore("legacy-writer").handle(LineBindingStore.key(f.scope),
                LineStoreCodec.legacy());
        assertNotNull(h.save(new Document(1, 9L, List.of(invalid), List.of(), List.of(), List.of()), null));
        h.close();
        Path file = findFile(f.rootDirectory(), "production-line-bindings", "bindings.rtsd");
        byte[] original = Files.readAllBytes(file);
        f.reopen();
        assertEquals(LoadState.READ_ONLY, f.bindings.state());
        assertTrue(f.bindings.all().isEmpty());
        assertTrue(f.bindings.loadIssues().get(0).contains("migration-rejected"), f.bindings.loadIssues().toString());
        assertArrayEquals(original, Files.readAllBytes(file), "original legacy file must be preserved");
        var rejection = f.bindings.upsertBinding(LineBindingStoreTest.proxy("new", 1, true)).orElseThrow();
        assertEquals("store_read_only", rejection.reason());
        assertEquals("RTS-EXEC-014", rejection.code());
        f.reopen();
        assertEquals(LoadState.READ_ONLY, f.bindings.state());
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test
    void futureEnvelopeVersionIsReadOnlyNeverDowngradedOrOverwritten(@TempDir Path tempDir) throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        assertTrue(f.bindings.upsertBinding(LineBindingStoreTest.proxy("line-a", 1, true)).isEmpty());
        Path file = findFile(f.rootDirectory(), "production-line-bindings", "bindings.rtsd");
        String currentText = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(currentText.contains("\"dataVersion\":2"), currentText.substring(0, Math.min(120, currentText.length())));
        String futureText = currentText.replace("\"dataVersion\":2", "\"dataVersion\":3");
        assertEquals(currentText.length(), futureText.length());
        byte[] futureBytes = futureText.getBytes(StandardCharsets.UTF_8);
        Files.write(file, futureBytes);
        f.reopen();
        assertEquals(LoadState.READ_ONLY, f.bindings.state());
        assertTrue(f.bindings.all().isEmpty());
        assertEquals(List.of("future-schema"), f.bindings.loadIssues());
        assertArrayEquals(futureBytes, Files.readAllBytes(file), "future schema file is never overwritten/downgraded");
        assertEquals("store_read_only",
                f.bindings.upsertBinding(LineBindingStoreTest.proxy("line-new", 1, true)).orElseThrow().reason());
        assertEquals("store_read_only", f.bindings.setEnabled("line-a", false).orElseThrow().reason());
        assertEquals("store_read_only", f.bindings.removeBinding("line-a", true, false).orElseThrow().reason());
        assertArrayEquals(futureBytes, Files.readAllBytes(file));
        f.reopen();
        assertEquals(LoadState.READ_ONLY, f.bindings.state());
        assertArrayEquals(futureBytes, Files.readAllBytes(file));
    }

    @Test
    void corruptFileIsPreservedReadOnlyWhileOtherDatasetsStillWork(@TempDir Path tempDir) throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = LineBindingStoreTest.proxy("line-a", 1, true);
        ExternalIoBinding io = LineBindingStoreTest.external("io-a", "line-a", IoRole.INPUT, proxy.inPort(),
                Map.of("gt:ingot", 3), 12L);
        assertTrue(f.externalIo.upsert(io, proxy).isEmpty());
        PassiveLine passive = new PassiveLine("line-p", "recipe.passive", List.of("gt:ingot"), false);
        assertTrue(f.passive.upsert(passive).isEmpty());
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        Path file = findFile(f.rootDirectory(), "production-line-bindings", "bindings.rtsd");
        Files.createDirectories(file.getParent());
        byte[] corrupt = "{this is not valid line-store json".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);
        f.reopen();
        assertEquals(LoadState.READ_ONLY, f.bindings.state());
        assertTrue(f.bindings.all().isEmpty());
        assertTrue(f.bindings.loadIssues().contains("bad-store-file"));
        assertTrue(f.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".bad-store-file")));
        assertArrayEquals(corrupt, Files.readAllBytes(file));
        assertEquals(LoadState.READY, f.externalIo.state());
        assertEquals(List.of(io), f.externalIo.all());
        assertEquals(LoadState.READY, f.passive.state());
        assertEquals(List.of(passive), f.passive.all());
        assertTrue(f.externalIo.updateBaseline("io-a", Map.of("gt:ingot", 4), 13L, proxy).isEmpty());
        assertEquals("store_read_only",
                f.bindings.upsertBinding(LineBindingStoreTest.proxy("line-b", 1, true)).orElseThrow().reason());
        assertArrayEquals(corrupt, Files.readAllBytes(file));
    }

    @Test
    void badRowsAreSkippedDuplicatesKeepFirstAndValidRecordsRemainWritable(@TempDir Path tempDir) throws Exception {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding first = LineBindingStoreTest.proxy("line-a", 1, true);
        LineBinding duplicate = new LineBinding("line-a", "duplicate second", LineMode.PROXY, false, 0,
                first.machinePos(), first.inPort(), first.outPort(), "recipe.duplicate", List.of(), 2);
        LineBinding invalid = new LineBinding("bad-invalid", "invalid record", LineMode.PROXY, true, 0,
                first.machinePos(), first.inPort(), first.outPort(), first.recipeRef(), List.of("not-allowed"), 1);
        LineBinding second = LineBindingStoreTest.proxy("line-b", 1, true);
        Document rawDocument = Document.current(4L, List.of(first, duplicate, invalid, second), List.of(), List.of());
        StoreHandle<Document> raw = f.dataStore.handle(LineBindingStore.key(f.scope), new LineStoreCodec());
        assertNotNull(raw.save(rawDocument, null));
        raw.close();
        f.reopen();
        assertEquals(LoadState.READY, f.bindings.state());
        assertEquals(List.of(first, second), f.bindings.all(), "first duplicate wins, invalid row skipped");
        assertEquals(4L, f.bindings.snapshot().revision());
        assertEquals(2, f.bindings.loadRejections().size());
        assertTrue(f.bindings.loadRejections().stream().anyMatch(r -> r.reason().equals("duplicate_line_id")));
        assertTrue(f.bindings.loadRejections().stream().anyMatch(r -> r.reason().equals("invalid_binding")));
        assertEquals(2, f.diagnostics.stream().filter(e -> e.reasonCode().endsWith(".bad-row")).count());
        assertNotNull(f.bindings.checksum());

        LineBinding next = new LineBinding("line-a", "fixed and bumped", LineMode.PROXY, true, 0,
                first.machinePos(), first.inPort(), first.outPort(), "recipe.v2", List.of(), 2);
        assertTrue(f.bindings.upsertBinding(next).isEmpty());
        assertEquals(5L, f.bindings.snapshot().revision());
        f.reopen();
        assertEquals(LoadState.READY, f.bindings.state());
        assertEquals(List.of(next, second), f.bindings.all());
        assertTrue(f.bindings.loadRejections().isEmpty(), "clean write after sanitized load has no bad rows");
        assertFalse(f.bindings.loadIssues().iterator().hasNext());

        // Codec row-level tolerance for syntactically shaped but missing/invalid fields.
        LineStoreCodec codec = new LineStoreCodec();
        EncodeContext encode = new EncodeContext(LineStoreCodec.KIND_BINDINGS, "test-scope");
        Json.Obj encodedRoot = (Json.Obj) codec.encode(encode, Document.current(8L, List.of(first), List.of(), List.of()));
        Json validRow = ((Json.Arr) encodedRoot.fields().get("bindings")).items().get(0);
        LinkedHashMap<String, Json> fields = new LinkedHashMap<>(encodedRoot.fields());
        fields.put("bindings", new Json.Arr(List.of(new Json.Obj(Map.of("lineId", new Json.Str("broken"))), validRow)));
        Document decoded = codec.decode(new DecodeContext(LineStoreCodec.KIND_BINDINGS, "test-scope"), new Json.Obj(fields));
        assertEquals(List.of(first), decoded.bindings());
        assertEquals(List.of("row-0-invalid"), decoded.issues());
        assertEquals(8L, decoded.revision());
    }

    @Test
    void staleConcurrentWriterIsRejectedReloadedAndNeverSilentlyOverwritesTheNewRecord(@TempDir Path tempDir)
            throws Exception {
        LineStoreFixture a = new LineStoreFixture(tempDir);
        LineStoreFixture b = new LineStoreFixture(tempDir);
        LineBinding first = LineBindingStoreTest.proxy("line-a", 1, true);
        assertTrue(a.bindings.upsertBinding(first).isEmpty());
        assertEquals(1L, a.bindings.snapshot().revision());
        assertNotNull(a.bindings.checksum());

        var conflict = b.bindings.upsertBinding(first).orElseThrow();
        assertEquals("RTS-EXEC-014", conflict.code());
        assertEquals("stale_revision", conflict.reason());
        assertEquals(LoadState.READY, b.bindings.state());
        assertEquals(List.of(first), b.bindings.all(), "reloaded latest persisted record, not its own write");
        assertEquals(1L, b.bindings.snapshot().revision());
        assertTrue(b.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".write-failed")
                && "RTS-DATA-005".equals(e.fields().get("underlyingCode"))));

        LineBinding second = new LineBinding("line-a", "winner version 2", LineMode.PROXY, true, 0,
                first.machinePos(), first.inPort(), first.outPort(), "recipe.winner", List.of(), 2);
        assertTrue(b.bindings.upsertBinding(second).isEmpty());
        assertEquals(2L, b.bindings.snapshot().revision());
        a.bindings.reload();
        assertEquals(List.of(second), a.bindings.all(), "first writer sees the newer winner; no lost update");
        assertEquals(2L, a.bindings.snapshot().revision());
        assertEquals("version_not_increasing", a.bindings.upsertBinding(first).orElseThrow().reason());
    }

    @Test
    void migratorPureBranchesCurrentPassThroughFutureUnknownAndRowIssuesRejected(@TempDir Path tempDir)
            throws Exception {
        LineBinding proxy = LineBindingStoreTest.proxy("line-a", 1, true);
        Document legacy = new Document(1, 5L, List.of(proxy), List.of(), List.of(), List.of());
        LineStoreMigrator.Result migrated = LineStoreMigrator.migrate(LineStoreCodec.KIND_BINDINGS, legacy);
        assertTrue(migrated.migrated());
        assertTrue(migrated.accepted());
        assertEquals(2, migrated.document().schemaVersion());
        assertEquals(6L, migrated.document().revision());
        assertEquals(List.of(proxy), migrated.document().bindings());

        Document current = migrated.document();
        LineStoreMigrator.Result unchanged = LineStoreMigrator.migrate(LineStoreCodec.KIND_BINDINGS, current);
        assertFalse(unchanged.migrated());
        assertTrue(unchanged.accepted());
        assertEquals(current, unchanged.document());
        assertTrue(unchanged.problems().isEmpty());

        Document future = new Document(3, 9L, List.of(proxy), List.of(), List.of(), List.of());
        LineStoreMigrator.Result futureResult = LineStoreMigrator.migrate(LineStoreCodec.KIND_BINDINGS, future);
        assertFalse(futureResult.accepted());
        assertEquals(List.of("future-schema"), futureResult.problems());

        Document unknown = new Document(0, 1L, List.of(proxy), List.of(), List.of(), List.of());
        assertEquals(List.of("unsupported-schema"),
                LineStoreMigrator.migrate(LineStoreCodec.KIND_BINDINGS, unknown).problems());
        Document withIssue = new Document(1, 1L, List.of(proxy), List.of(), List.of(), List.of("row-0-invalid"));
        assertFalse(LineStoreMigrator.migrate(LineStoreCodec.KIND_BINDINGS, withIssue).accepted());

        LineStoreCodec codec = new LineStoreCodec();
        EncodeContext encode = new EncodeContext(LineStoreCodec.KIND_BINDINGS, "test-scope");
        Json.Obj root = (Json.Obj) codec.encode(encode, Document.current(7L, List.of(proxy), List.of(), List.of()));
        Document decoded = codec.decode(new DecodeContext(LineStoreCodec.KIND_BINDINGS, "test-scope"), root);
        assertEquals(proxy, decoded.bindings().get(0));
        assertEquals(7L, decoded.revision());
        assertTrue(decoded.issues().isEmpty());
    }

    private static Path findFile(Path root, String kindSegment, String fileName) throws Exception {
        List<Path> found = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().equals(fileName))
                    .filter(p -> p.toString().replace('\\', '/').contains(kindSegment)).forEach(found::add);
        }
        assertFalse(found.isEmpty(), "expected persisted file " + kindSegment + "/" + fileName);
        return found.get(0);
    }
}
