package com.gtnhrts.rts.test.core.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.test.testkit.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ImportDryRunTest {
    static final class Fixture {
        final FakeFileOps files;
        final FakeClock clock;
        final RecordingSink sink;
        final ImportRegistry registry;
        final BackupStore backups;
        final ImportFramework framework;
        final DataStoreImpl store;
        final ScopeId target = ScopeId.solo("World");
        final Path root = Path.of("legacy-src");
        Fixture() {
            files = new FakeFileOps();
            clock = new FakeClock(1_000_000L);
            sink = new RecordingSink();
            store = new DataStoreImpl(DataRoot.of(Path.of("game")), new KindRegistry(), files, clock, sink, "session");
            registry = new ImportRegistry();
            backups = new BackupStore(Path.of("backups/imports"), files);
            framework = new ImportFramework(files, store, registry, backups, sink, clock);
            framework.registerScope(target);
        }
        void seed(String relative, String text) { files.seed(root.resolve(relative), text.getBytes(StandardCharsets.UTF_8)); }
        ImportDecision decision(String id, ImportMode mode, ImportKind... kinds) {
            EnumMap<ImportKind, ImportKindPolicy> policies = new EnumMap<>(ImportKind.class);
            for (ImportKind kind : kinds) policies.put(kind, ImportKindPolicy.IMPORT);
            return new ImportDecision(id, mode, policies, ConflictPolicy.SKIP, ScopeKey.of(target).value(), null, false);
        }
    }
    static final Codec<String> STRINGS = new Codec<>() {
        @Override public int dataVersion() { return 1; }
        @Override public Json encode(EncodeContext ctx, String value) { return new Json.Str(value); }
        @Override public String decode(DecodeContext ctx, Json json) {
            if (!(json instanceof Json.Str s)) throw new DataCodecException("$", "string required");
            return s.value();
        }
    };
    static class Scripted implements Importer {
        final ImportKind kind;
        final String id;
        final List<String> docs = new ArrayList<>();
        boolean corrupt;
        boolean tooNew;
        boolean throwBeforeWrite;
        boolean throwAfterWrites;
        Scripted(ImportKind kind, String id) { this.kind = kind; this.id = id; }
        Scripted docs(String... values) { docs.addAll(List.of(values)); return this; }
        @Override public ImportKind kind() { return kind; }
        @Override public String id() { return id; }
        @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
            if (corrupt) {
                ctx.reportCounts(docs.size(), 0, 0, 0, 1);
                return List.of(ImportDiagnostic.error("RTS-DATA-001", "rts.core.migrate.corrupt", "legacy.json", "truncated"));
            }
            if (tooNew) {
                ctx.reportCounts(docs.size(), 0, 0, 0, 1);
                return List.of(ImportDiagnostic.error("RTS-DATA-002", "rts.core.migrate.tooNew", "legacy.json", "dataVersion"));
            }
            ctx.reportCounts(docs.size(), docs.size(), 0, 0, 0);
            return List.of();
        }
        @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) {
            if (throwBeforeWrite) throw new IllegalStateException("importer failed");
            int accepted = 0;
            int skipped = 0;
            List<ImportConflict> conflicts = new ArrayList<>();
            for (int i = 0; i < docs.size(); i++) {
                String name = docs.get(i).substring(0, docs.get(i).indexOf('='));
                String value = docs.get(i).substring(docs.get(i).indexOf('=') + 1);
                ImportContext.WriteResult result = ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION,
                        "routes", name), STRINGS, value);
                if (result.written()) accepted++; else skipped++;
                if (result.conflict()) conflicts.add(new ImportConflict(kind, name, result.targetKey().name(), "existing",
                        List.of("SKIP", "KEEP_BOTH")));
                if (throwAfterWrites && i == 0) throw new IllegalStateException("late failure");
            }
            return new ImportSummary(kind, docs.size(), accepted, skipped, 0, conflicts, List.of());
        }
    }

    @Test
    void dryRunIsZeroWriteDeterministicCompleteAndKeepsSourceBytes() throws Exception {
        Fixture fx = new Fixture();
        fx.seed("config/queues/a.json", "{\"rows\":[\"one\",\"two\"]}");
        Scripted queue = (Scripted) new Scripted(ImportKind.QUEUE, "queue.v1").docs("alpha=one", "beta=two");
        assertTrue(fx.registry.register(queue));
        assertFalse(fx.registry.register(new Scripted(ImportKind.QUEUE, "other")));
        assertFalse(fx.registry.register(new Scripted(ImportKind.PIN, "queue.v1")));
        List<ImportSource> discovered = fx.framework.discover(fx.root);
        assertEquals(1, discovered.size());
        assertEquals(1, queue.docs.size() - 1);
        ImportDecision decision = fx.decision("dry-1", ImportMode.DRY_RUN, ImportKind.QUEUE);
        ImportReport first = fx.framework.dryRun("dry-1", decision);
        ImportReport second = fx.framework.dryRun("dry-1", decision);
        assertEquals(first.dryRunDigest(), second.dryRunDigest());
        assertTrue(first.applyAllowed());
        assertEquals(ImportKind.values().length, first.files().size());
        assertEquals(1, first.files().get(ImportKind.QUEUE));
        assertEquals(2, first.records().get(ImportKind.QUEUE));
        assertEquals(2, first.accepted().get(ImportKind.QUEUE));
        assertEquals(0, first.conflicts().get(ImportKind.PIN));
        assertTrue(first.conflictList().isEmpty());
        assertTrue(first.diagnostics().isEmpty());
        assertEquals(discovered.get(0).sha256(), ImportCodec.sha256(fx.files.readAllBytes(fx.root.resolve("config/queues/a.json"))));
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "alpha"), STRINGS).load().isEmpty());
        assertEquals("sha256:" + ImportCodec.sha256(ImportCodec.canonicalJson("{\"rows\":[\"one\",\"two\"]}").getBytes(StandardCharsets.UTF_8)),
                "sha256:" + discovered.get(0).sha256().replaceAll("^$", "x"));
        assertTrue(ImportCodec.isTooNew("{\"dataVersion\":2}"));
        assertFalse(ImportCodec.isTooNew("{\"dataVersion\":1}"));
        assertTrue(ImportCodec.jsonDataVersion("{}") == 1);
        assertThrows(IllegalArgumentException.class, () -> ImportCodec.canonicalJson("{broken"));
    }

    @Test
    void corruptTooNewOversizeAndMissingImporterRejectOnlyTheirKinds() {
        Fixture fx = new Fixture();
        fx.seed("corrupt.json", "{truncated");
        Scripted badQueue = (Scripted) new Scripted(ImportKind.QUEUE, "q").docs("alpha=one");
        badQueue.corrupt = true;
        Scripted goodPin = (Scripted) new Scripted(ImportKind.PIN, "p").docs("pin=value");
        Scripted tooNew = (Scripted) new Scripted(ImportKind.FAVORITE, "f").docs("fav=value");
        tooNew.tooNew = true;
        fx.registry.register(badQueue); fx.registry.register(goodPin); fx.registry.register(tooNew);
        fx.framework.discover(fx.root);
        ImportDecision decision = fx.decision("dry-bad", ImportMode.DRY_RUN, ImportKind.QUEUE, ImportKind.PIN,
                ImportKind.FAVORITE, ImportKind.CROP);
        ImportReport report = fx.framework.dryRun("dry-bad", decision);
        assertFalse(report.applyAllowed());
        assertEquals(1, report.rejected().get(ImportKind.QUEUE));
        assertEquals(1, report.rejected().get(ImportKind.FAVORITE));
        assertEquals(1, report.rejected().get(ImportKind.CROP));
        assertEquals(1, report.accepted().get(ImportKind.PIN));
        assertTrue(report.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-DATA-001")));
        assertTrue(report.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-DATA-002")));
        assertTrue(report.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-DATA-006")));
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class, () -> fx.framework.apply(new ImportDecision(
                "dry-bad", ImportMode.APPLY, decision.kinds(), decision.onConflict(), decision.targetScope(),
                report.dryRunDigest(), true))).code());
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "pin"), STRINGS).load().isEmpty());

        Fixture tiny = new Fixture();
        tiny.seed("big.json", "0123456789");
        tiny.registry.register(new Scripted(ImportKind.QUEUE, "q").docs("a=b"));
        SourceScanner scanner = new SourceScanner(tiny.files, 10, 4);
        ImportFramework limited = new ImportFramework(tiny.files, tiny.store, tiny.registry, tiny.backups, tiny.sink,
                tiny.clock, scanner);
        limited.registerScope(tiny.target);
        limited.discover(tiny.root);
        ImportReport large = limited.dryRun("dry-large", tiny.decision("dry-large", ImportMode.DRY_RUN, ImportKind.QUEUE));
        assertFalse(large.applyAllowed());
        assertTrue(large.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-DATA-003")));
        assertTrue(large.sources().get(0).warnings().stream().anyMatch(w -> w.startsWith("file-too-large")));
    }
}
